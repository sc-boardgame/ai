package ai.sim.postmortem;

import ai.brain.eval.Evaluator;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.router.Cluster;
import ai.brain.seat.Bot;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlaybookOrderPlanner;
import ai.tactician.Rollout;
import engine.Engine;
import engine.ReduceResult;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.event.Event;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Rates one decision in hindsight: every candidate is applied to the <em>true</em> full state the
 * seat could not see, played out with reflex bots to the end of the round, and scored by the
 * evaluator for the seat; the mean over the samples is the candidate's worth. This is the
 * tactician's own search ({@code ai.tactician.Search}) with the determinizer replaced by the truth
 * — the hidden hands, decks and face-down tokens are what actually happened — so it can see what no
 * layer of the bot could at play time, which is why it is an offline tool
 * (docs/architecture.md §5.9 "Any journal record can be exported as a position test") and never a
 * player. Deterministic given its seed: the same game rates the same way twice.
 *
 * <p>The candidates are the ones the bot journaled plus, when the legal list is short enough,
 * every legal command — so a best command the bot never shortlisted shows up as a
 * generator miss rather than being invisible.
 */
public final class Counterfactual {

    /**
     * How hard to look: rollouts per candidate, their step cap, how many of the bot's candidates and
     * how short a legal list is replayed in full, which clusters are rated at all, and how many
     * decisions per game (0 = every one).
     */
    public record Budget(int samples, int stepCap, int maxCandidates, int maxLegal, Set<Cluster> clusters, int maxDecisions) {
        public Budget {
            clusters = Set.copyOf(clusters);
        }

        /** The decisions worth rating: everything a policy weighs, minus setup (a whole game away from any horizon). */
        public static final Set<Cluster> RATED = rated();

        public static final Budget QUICK = new Budget(2, 200, 6, 8, RATED, 0);
        public static final Budget STANDARD = new Budget(4, 320, 8, 12, RATED, 0);

        private static Set<Cluster> rated() {
            EnumSet<Cluster> out = EnumSet.allOf(Cluster.class);
            out.removeAll(EnumSet.of(Cluster.SINGLE_CANDIDATE, Cluster.MECHANICAL, Cluster.UNKNOWN,
                    Cluster.SETUP_CHOOSE_FACTION, Cluster.SETUP_CHOOSE_LEADERSHIP, Cluster.SETUP_PLACE_PLANET,
                    Cluster.SETUP_PLACE_BASE, Cluster.SETUP_PLACE_Z_AXIS_ROUTE, Cluster.SETUP_PLACE_STARTING_FORCES,
                    Cluster.SETUP_PLACE_INSTALLATION));
            return out;
        }

        public Budget withClusters(Set<Cluster> only) {
            return new Budget(samples, stepCap, maxCandidates, maxLegal, only, maxDecisions);
        }

        public Budget withMaxDecisions(int n) {
            return new Budget(samples, stepCap, maxCandidates, maxLegal, clusters, n);
        }
    }

    private final Engine engine;
    private final Catalog catalog;
    private final Rollout rollout;
    private final Budget budget;
    private final long seed;
    private final Map<Long, ReflexBot> playoutBots = new HashMap<>();

    public Counterfactual(Engine engine, Catalog catalog, Budget budget, long seed) {
        this.engine = engine;
        this.catalog = catalog;
        this.rollout = new Rollout(engine, catalog, new Evaluator());
        this.budget = budget;
        this.seed = seed;
    }

    public Budget budget() {
        return budget;
    }

    /**
     * Rates {@code decision}, made by {@code seat} at {@code before} (the full state) with
     * {@code input} and {@code memory}; empty when the cluster is not rated or there was nothing to
     * choose between.
     */
    public Optional<Verdict> rate(String source, long gameSeed, GameState before, PlayerId seat, SeatInput input,
                                  SeatMemory memory, Decision decision) {
        if (!budget.clusters().contains(decision.cluster())) {
            return Optional.empty();
        }
        Map<Command, Double> botScores = new LinkedHashMap<>();
        botScores.put(decision.command(), Double.NaN);
        for (Candidate c : decision.candidates()) {
            if (c.command().equals(decision.command())) {
                botScores.put(c.command(), c.score());
            }
        }
        LinkedHashSet<Command> candidates = new LinkedHashSet<>();
        candidates.add(decision.command());
        for (Candidate c : decision.candidates()) {
            if (candidates.size() >= budget.maxCandidates()) {
                break;
            }
            if (input.legal().contains(c.command())) {
                candidates.add(c.command());
                botScores.putIfAbsent(c.command(), c.score());
            }
        }
        if (input.legal().size() <= budget.maxLegal()) {
            candidates.addAll(input.legal());
        }
        if (candidates.size() < 2) {
            return Optional.empty();
        }
        List<Verdict.Scored> scores = new ArrayList<>();
        Verdict.Scored chosen = null;
        Verdict.Scored best = null;
        for (Command c : candidates) {
            double total = 0;
            int completed = 0;
            for (int i = 0; i < budget.samples(); i++) {
                long sampleSeed = seed ^ (input.seq() * 31 + i) * 0x9E3779B97F4A7C15L;
                Optional<Double> score = playOut(before, seat, memory, c, sampleSeed);
                if (score.isPresent()) {
                    total += score.get();
                    completed++;
                }
            }
            double mean = completed == 0 ? Double.NaN : total / completed;
            boolean wasCandidate = botScores.containsKey(c);
            Verdict.Scored scored = new Verdict.Scored(c, mean, completed, wasCandidate, botScores.getOrDefault(c, Double.NaN));
            scores.add(scored);
            if (c.equals(decision.command())) {
                chosen = scored;
            }
            if (!Double.isNaN(mean) && (best == null || mean > best.score() + 1e-9)) {
                best = scored;
            }
        }
        if (chosen == null || best == null || Double.isNaN(chosen.score())) {
            return Optional.empty();
        }
        return Optional.of(new Verdict(source, gameSeed, seat, input.seq(), memory.round(), decision.cluster(), decision.provider(),
                chosen.command(), chosen.score(), best.command(), best.score(), best.wasCandidate(), scores));
    }

    /** Applies {@code command} to the true state and plays the round out with reflex bots; empty if refused or unfinished. */
    private Optional<Double> playOut(GameState before, PlayerId seat, SeatMemory memory, Command command, long sampleSeed) {
        ReduceResult result;
        try {
            result = engine.reduce(before, command);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (!(result instanceof ReduceResult.Reduced reduced)) {
            return Optional.empty();
        }
        Map<PlayerId, Bot> bots = new HashMap<>();
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        for (PlayerId p : before.players().keySet()) {
            bots.put(p, playoutBot(p, sampleSeed));
            memories.put(p, p.equals(seat) ? memory.afterCommand(command) : SeatMemory.fresh(p));
        }
        for (Event e : reduced.events()) {
            for (Map.Entry<PlayerId, SeatMemory> m : memories.entrySet()) {
                m.setValue(m.getValue().afterEvent(EventRedactor.redact(e, m.getKey())));
            }
        }
        Rollout.Result r = rollout.play(reduced.state(), seat, bots, memories, Rollout.Horizon.roundEnd(), budget.stepCap());
        return r.completed() ? Optional.of(r.score()) : Optional.empty();
    }

    private ReflexBot playoutBot(PlayerId p, long sampleSeed) {
        return playoutBots.computeIfAbsent(sampleSeed * 31 + p.leader().hashCode(),
                k -> new ReflexBot(p, catalog, PolicyProfile.DEFAULT, sampleSeed, new PlaybookOrderPlanner()));
    }
}
