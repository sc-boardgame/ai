package ai.tactician;

import ai.brain.board.Board;
import ai.brain.eval.Evaluator;
import ai.brain.plan.OrderPlanner;
import ai.brain.plan.RankedPlacement;
import ai.brain.reflex.Situation;
import engine.command.Command;
import java.util.Comparator;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import ai.brain.reflex.ReflexBot;
import ai.brain.reflex.policies.MobilizePolicy;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionContext;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlaybookOrderPlanner;
import engine.Engine;
import engine.EngineImpl;
import engine.catalog.Catalog;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.OrderId;
import engine.state.PlayerId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The Medium-tier player (docs/architecture.md §5.4, §5.8): a {@link ReflexBot} whose Move Units
 * step is chosen by search. When a Mobilize order opens, the candidate stances — the reflex
 * default, hold (claim only), stay, and an all-in attack on each enemy area of the planet — are
 * each played out over {@code samples} determinizations until the order and any battle it starts
 * have resolved, and the stance with the best mean (or, for a defensive temperament, the worst
 * quarter) evaluator score is committed to for the rest of the order. Every other decision is the
 * reflex layer's. Deterministic given the game seed.
 */
public final class TacticalBot implements Bot {

    /**
     * Search effort: {@code samples} determinizations per Move Units stance, {@code battleTopK}
     * candidates × {@code battleSamples} determinizations per battle decision, and the playout
     * step cap. {@code battleSamples} 0 leaves battles to the reflex heuristics.
     */
    public record Budget(int samples, int stepCap, int battleTopK, int battleSamples, int planningTopK, int planningSamples,
                         int ismctsIterations, int shoppingTopK, int shoppingSamples) {
        public static final Budget MEDIUM = new Budget(6, 160, 5, 4, 3, 2, 0, 3, 2);
        public static final Budget HARD = new Budget(16, 240, 8, 12, 4, 6, 0, 4, 4);
        /** The Commander tier (docs/architecture.md §5.8): Hard plus ISMCTS for card placement. */
        public static final Budget COMMANDER = new Budget(16, 240, 8, 12, 4, 6, 60, 4, 4);
        public static final Budget REFLEX_BATTLES = new Budget(6, 160, 0, 0, 0, 0, 0, 0, 0);

        public Budget(int samples, int stepCap, int battleTopK, int battleSamples, int planningTopK, int planningSamples,
                      int ismctsIterations) {
            this(samples, stepCap, battleTopK, battleSamples, planningTopK, planningSamples, ismctsIterations, 0, 0);
        }

        public Budget(int samples, int stepCap) {
            this(samples, stepCap, 5, 4, 3, 2, 0);
        }

        public Budget(int samples, int stepCap, int battleTopK, int battleSamples) {
            this(samples, stepCap, battleTopK, battleSamples, 3, 2, 0);
        }

        public Budget(int samples, int stepCap, int battleTopK, int battleSamples, int planningTopK, int planningSamples) {
            this(samples, stepCap, battleTopK, battleSamples, planningTopK, planningSamples, 0);
        }
    }

    private final PlayerId seat;
    private final Catalog catalog;
    private final PolicyProfile profile;
    private final long gameSeed;
    private final OrderPlanner planner;
    private final Budget budget;
    private final Engine engine;
    private final Rollout rollout;
    private final ReflexBot reflex;
    /**
     * A stance is committed to for one order of one round: order ids recur every round ({@code
     * OrderId} is owner, type, special flag and a per-round index), so keyed by the id alone a
     * stance chosen in round 1 would silently answer the same-numbered Mobilize of every later
     * round without a search (ui-browser#71).
     */
    private record Commitment(int round, OrderId order) {
    }

    private final Map<Commitment, MobilizePolicy.Stance> committed = new HashMap<>();
    private final Map<MobilizePolicy.Stance, ReflexBot> byStance = new HashMap<>();
    private final BattleSearch battles;
    private final Search search;
    private final CardPlacementIsmcts ismcts;

    public TacticalBot(PlayerId seat, Catalog catalog, PolicyProfile profile, long gameSeed, Budget budget) {
        this(seat, catalog, profile, gameSeed, new PlaybookOrderPlanner(), budget);
    }

    public TacticalBot(PlayerId seat, Catalog catalog, PolicyProfile profile, long gameSeed, OrderPlanner planner, Budget budget) {
        this(seat, catalog, profile, gameSeed, planner, budget, new Evaluator());
    }

    /** With an explicit evaluator — the tuning loop's entry point (docs/architecture.md §5.7). */
    public TacticalBot(PlayerId seat, Catalog catalog, PolicyProfile profile, long gameSeed, OrderPlanner planner, Budget budget,
                       Evaluator evaluator) {
        this.seat = seat;
        this.catalog = catalog;
        this.profile = profile;
        this.gameSeed = gameSeed;
        this.planner = planner;
        this.budget = budget;
        this.engine = new EngineImpl(catalog);
        this.rollout = new Rollout(engine, catalog, evaluator);
        this.reflex = new ReflexBot(seat, catalog, profile, gameSeed, planner);
        this.search = new Search(engine, catalog, rollout, seat, profile, gameSeed, planner, reflex);
        this.battles = budget.battleSamples() > 0
                ? new BattleSearch(catalog, search, budget.battleTopK(), budget.battleSamples(), budget.stepCap()) : null;
        this.ismcts = budget.ismctsIterations() > 0
                ? new CardPlacementIsmcts(engine, catalog, rollout, seat, profile, gameSeed, planner, budget.stepCap()) : null;
    }

    @Override
    public PlayerId seat() {
        return seat;
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        DecisionContext context = DecisionRouter.classify(input.view(), input.legal());
        if (ismcts != null && context.cluster() == Cluster.BATTLE_CARD_PLACEMENT
                && input.legal().stream().anyMatch(c -> c instanceof Command.PlaceStandardCard)) {
            Frame.BattleFrame battle = context.frame(Frame.BattleFrame.class).orElseThrow();
            return ismcts.choose(input, memory, battle, budget.ismctsIterations(), gameSeed ^ (input.seq() * 0x9E3779B97F4A7C15L));
        }
        if (battles != null && isBattleChoice(context.cluster())) {
            Decision reflexAnswer = reflex.decide(input, memory);
            return battles.decide(context.cluster(), input, memory, reflexAnswer).orElse(reflexAnswer);
        }
        if (context.cluster() == Cluster.PLANNING_PLACE_ORDER && budget.planningSamples() > 0) {
            return planPlacement(context, input, memory);
        }
        if ((context.cluster() == Cluster.BUILD_PURCHASES || context.cluster() == Cluster.RESEARCH) && budget.shoppingSamples() > 0) {
            return shop(context, input, memory);
        }
        if (context.cluster() != Cluster.MOBILIZE_MOVE_UNITS) {
            return reflex.decide(input, memory);
        }
        Frame.MobilizeFrame frame = context.frame(Frame.MobilizeFrame.class).orElseThrow();
        Commitment key = new Commitment(memory.round(), frame.order());
        MobilizePolicy.Stance stance = committed.get(key);
        List<Candidate> weighed = null;
        if (stance == null) {
            if (!frame.movedThisOrder().isEmpty()) {
                stance = MobilizePolicy.Stance.DEFAULT; // joined mid-order (a restart): play it out by reflex
            } else {
                StanceChoice choice = choose(input, memory, frame);
                stance = choice.stance();
                weighed = choice.weighed();
            }
            committed.put(key, stance);
        }
        Decision d = withStance(stance).decide(input, memory);
        // The decision that picked the stance journals what every stance scored (docs/system.md
        // §11: a decision with one zero-scored candidate cannot be diagnosed); the rest of the
        // order journals the reflex policy's own candidates under the committed stance.
        return new Decision(d.command(), d.cluster(), "tactician.mobilize[" + stance + "]",
                weighed != null ? weighed : d.candidates(), d.playInstance());
    }

    /**
     * The Planning-phase simulation of docs/architecture.md §6.6: the planner's top placements are
     * each played to the next Planning phase over determinizations — opponents' remaining
     * placements come from their reflex bots on the sampled state — and scored at Regrouping.
     */
    private Decision planPlacement(DecisionContext context, SeatInput input, SeatMemory memory) {
        List<Command.PlaceOrder> offered = input.legal().stream()
                .filter(Command.PlaceOrder.class::isInstance).map(Command.PlaceOrder.class::cast).toList();
        Situation situation = new Situation(context, input, memory, new Board(input.view(), catalog), profile,
                DecisionRng.of(gameSeed, seat, input.seq()));
        List<RankedPlacement> ranked = new ArrayList<>(planner.rank(situation, offered));
        ranked.sort(Comparator.comparingDouble((RankedPlacement r) -> -r.score()));
        ranked = preferredVariants(ranked);
        if (ranked.size() < 2) {
            return reflex.decide(input, memory);
        }
        List<RankedPlacement> top = ranked.subList(0, Math.min(budget.planningTopK(), ranked.size()));
        List<Command> candidates = top.stream().map(r -> (Command) r.command()).toList();
        List<Candidate> scored = search.evaluate(input, memory, candidates, Rollout.Horizon.roundEnd(),
                budget.planningSamples(), Math.max(budget.stepCap(), 220));
        Candidate best = null;
        for (Candidate c : scored) {
            if (!Double.isNaN(c.score()) && (best == null || c.score() > best.score() + 1e-9)) {
                best = c;
            }
        }
        if (best == null) {
            return reflex.decide(input, memory);
        }
        Command chosen = best.command();
        Optional<String> instance = top.stream().filter(r -> r.command().equals(chosen)).findFirst()
                .flatMap(RankedPlacement::playInstance);
        return new Decision(chosen, Cluster.PLANNING_PLACE_ORDER, "tactician.planning", scored, instance);
    }

    /**
     * One candidate per (type, planet): the variant the planner ranked higher. The ordinary and the
     * gold token for the same order are the same placement as far as the search is concerned, and
     * whether the gold flag is worth spending is a rules question the planner has already answered
     * ({@code SPO-BW-035}: a token the Special Order Pool has no room for cannot be executed at all,
     * only traded for an Event card) — not a tie for a two-sample rollout to re-open, which it
     * cannot read anyway, since a forfeited order still draws a card the evaluator likes. Collapsing
     * the pair also stops a near-duplicate from eating one of the few {@code planningTopK} slots.
     *
     * @param ranked the planner's placements, already in descending score order
     */
    static List<RankedPlacement> preferredVariants(List<RankedPlacement> ranked) {
        List<RankedPlacement> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RankedPlacement r : ranked) {
            if (seen.add(r.command().type() + "@" + r.command().planet().name())) {
                out.add(r);
            }
        }
        return out;
    }

    /**
     * The shopping-list check of docs/architecture.md §5.4 (A4): the reflex Build/Research
     * heuristics rank the purchases; the top few are played to the order's resolution over
     * determinizations and the best-scoring one is bought. Passes are always among the candidates.
     */
    private Decision shop(DecisionContext context, SeatInput input, SeatMemory memory) {
        Decision reflexAnswer = reflex.decide(input, memory);
        Optional<OrderId> order = context.frame(Frame.BuildFrame.class).map(Frame.BuildFrame::order)
                .or(() -> context.frame(Frame.ResearchFrame.class).map(Frame.ResearchFrame::order));
        if (order.isEmpty() || reflexAnswer.candidates().size() < 2) {
            return reflexAnswer;
        }
        List<Candidate> ranked = new ArrayList<>(reflexAnswer.candidates());
        ranked.sort(Comparator.comparingDouble((Candidate c) -> -c.score()));
        List<Command> candidates = new ArrayList<>();
        for (Candidate c : ranked) {
            if (candidates.size() >= budget.shoppingTopK()) {
                break;
            }
            if (input.legal().contains(c.command())) {
                candidates.add(c.command());
            }
        }
        if (!candidates.contains(reflexAnswer.command()) && input.legal().contains(reflexAnswer.command())) {
            candidates.add(reflexAnswer.command());
        }
        for (Command c : input.legal()) {
            if ((c instanceof Command.PassBuildStep || c instanceof Command.PassResearchStep) && !candidates.contains(c)) {
                candidates.add(c);
            }
        }
        if (candidates.size() < 2) {
            return reflexAnswer;
        }
        List<Candidate> scored = search.evaluate(input, memory, candidates, Rollout.Horizon.orderResolved(order.get()),
                budget.shoppingSamples(), budget.stepCap());
        Candidate best = null;
        for (Candidate c : scored) {
            if (!Double.isNaN(c.score()) && (best == null || c.score() > best.score() + 1e-9)) {
                best = c;
            }
        }
        if (best == null) {
            return reflexAnswer;
        }
        Command chosen = best.command();
        // The reflex answer carries a composed payment; a plain candidate from the offered list gets one too.
        Command paid = ai.brain.reflex.PaymentPlanner.recompose(new Board(input.view(), catalog), chosen);
        return new Decision(paid, context.cluster(), "tactician.shopping", scored, Optional.empty());
    }

    private static boolean isBattleChoice(Cluster cluster) {
        return cluster == Cluster.BATTLE_ARRANGEMENT || cluster == Cluster.BATTLE_SUPPORT
                || cluster == Cluster.BATTLE_CARD_PLACEMENT || cluster == Cluster.BATTLE_RETREAT
                || cluster == Cluster.BATTLE_START_ABILITIES;
    }

    private ReflexBot withStance(MobilizePolicy.Stance stance) {
        return byStance.computeIfAbsent(stance, s -> new ReflexBot(seat, catalog, profile, gameSeed, planner, s));
    }

    /**
     * The stance the search settled on, and every stance it weighed as a candidate: the command
     * that stance's reflex policy would submit right now, scored with the stance's aggregate.
     * Stances that open with the same command (the default and hold stances usually do) share one
     * candidate at the better of their scores.
     */
    private record StanceChoice(MobilizePolicy.Stance stance, List<Candidate> weighed) {
    }

    /** Flat Monte Carlo over determinizations for each candidate stance. */
    private StanceChoice choose(SeatInput input, SeatMemory memory, Frame.MobilizeFrame frame) {
        Board board = new Board(input.view(), catalog);
        List<MobilizePolicy.Stance> candidates = new ArrayList<>(List.of(
                MobilizePolicy.Stance.DEFAULT, MobilizePolicy.Stance.HOLD, MobilizePolicy.Stance.STAY));
        for (int a = 0; a < board.areaCount(frame.planet()); a++) {
            if (!board.enemyUnitsIn(frame.planet(), a).isEmpty()) {
                candidates.add(MobilizePolicy.Stance.attack(a));
            }
        }
        DecisionRng rng = DecisionRng.of(gameSeed, seat, input.seq());
        Map<MobilizePolicy.Stance, double[]> scores = new HashMap<>();
        for (int i = 0; i < budget.samples(); i++) {
            long sampleSeed = gameSeed ^ (input.seq() * 31 + i) * 0x9E3779B97F4A7C15L;
            GameState sample = Determinizer.sample(input.view(), catalog, memory, sampleSeed);
            for (MobilizePolicy.Stance stance : candidates) {
                Map<PlayerId, Bot> bots = new HashMap<>();
                Map<PlayerId, SeatMemory> memories = new HashMap<>();
                for (PlayerId p : sample.players().keySet()) {
                    bots.put(p, p.equals(seat) ? withStance(stance)
                            : new ReflexBot(p, catalog, PolicyProfile.DEFAULT, sampleSeed, planner));
                    memories.put(p, p.equals(seat) ? memory : SeatMemory.fresh(p));
                }
                Rollout.Result r = rollout.play(sample, seat, bots, memories,
                        Rollout.Horizon.orderResolved(frame.order()), budget.stepCap());
                double[] acc = scores.computeIfAbsent(stance, s -> new double[budget.samples()]);
                acc[i] = r.completed() ? r.score() : Double.NaN;
            }
        }
        Map<Command, Double> weighed = new LinkedHashMap<>();
        MobilizePolicy.Stance best = MobilizePolicy.Stance.DEFAULT;
        double bestValue = Double.NEGATIVE_INFINITY;
        for (MobilizePolicy.Stance stance : candidates) {
            double value = aggregate(scores.get(stance), profile.temperament());
            if (Double.isNaN(value)) {
                continue;
            }
            weighed.merge(withStance(stance).decide(input, memory).command(), value, Math::max);
            if (value > bestValue + 1e-9 || (Math.abs(value - bestValue) <= 1e-9 && stance == MobilizePolicy.Stance.DEFAULT)) {
                bestValue = value;
                best = stance;
            }
        }
        List<Candidate> ranking = new ArrayList<>();
        weighed.forEach((command, value) -> ranking.add(new Candidate(command, value)));
        return new StanceChoice(best, ranking);
    }

    /** Mean for most temperaments; the lower quartile for a defensive one (docs/architecture.md §5.8). */
    static double aggregate(double[] samples, Temperament temperament) {
        return Search.aggregate(samples, temperament);
    }

    /** The stance committed to for {@code order} in {@code round} (a seat memory's count), if the bot has decided one. */
    public Optional<MobilizePolicy.Stance> stanceFor(int round, OrderId order) {
        return Optional.ofNullable(committed.get(new Commitment(round, order)));
    }
}
