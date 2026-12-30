package ai.tactician.round;

import ai.api.RoundPlan;
import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.board.ScenarioAims;
import ai.brain.eval.Evaluator;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlaybookOrderPlanner;
import ai.playbook.PlanExecutor;
import ai.tactician.Determinizer;
import ai.tactician.Rollout;
import engine.EngineImpl;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.state.Base;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.RouteId;
import engine.state.Unit;
import engine.state.UnitLocation;
import engine.state.VictoryResolution;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Plays a {@link RoundPlan} to the end of the round in the real engine before a token is placed.
 * {@link #rehearse} plays it against opponents who do nothing, so whatever goes wrong is the
 * plan's own fault: orders that cannot do what they are for, purchases that cannot be paid, a base
 * left without a unit. {@link #score} plays it against opponents who do act.
 */
public final class PlanTrial {

    /** {@code problems} is empty for a plan whose every order does what it is for; {@code shortfalls} are lesser misses. */
    public record Rehearsal(List<String> problems, List<String> shortfalls, GameState end, boolean completed) {
    }

    private static final int STEP_CAP = 800;

    /** What a game that is over counts in one deal, more than any position but not so much that a single deal decides. */
    private static final double DECIDED = 100;

    /** The same where the Event deck had to play along: its cards fall as they like, whatever the plan. */
    private static final double LUCK = 25;

    private final PlayerId seat;
    private final Catalog catalog;
    private final long gameSeed;
    private final Rollout rollout;
    private final EngineImpl engine;
    private final Evaluator evaluator;

    public PlanTrial(PlayerId seat, Catalog catalog, long gameSeed, Evaluator evaluator) {
        this.seat = seat;
        this.catalog = catalog;
        this.gameSeed = gameSeed;
        this.engine = new EngineImpl(catalog);
        this.evaluator = evaluator;
        this.rollout = new Rollout(engine, catalog, evaluator);
    }

    public Rehearsal rehearse(RoundPlan plan, SeatInput input, SeatMemory memory) {
        return rehearse(new PlanExecutor(plan), input, memory);
    }

    /** Rehearses the rest of a round under way; {@code executor} is used up by it. */
    public Rehearsal rehearse(PlanExecutor executor, SeatInput input, SeatMemory memory) {
        GameState start = Determinizer.sample(input.view(), catalog, memory, gameSeed ^ input.seq());
        PlanFollower me = new PlanFollower(seat, catalog, gameSeed, executor);
        Rollout.Result r = run(start, memory, me, false, gameSeed);
        List<String> problems = new ArrayList<>();
        List<String> shortfalls = new ArrayList<>();
        for (PlanExecutor.Miss m : me.executor().misses()) {
            (m.serious() ? problems : shortfalls).add(m.what());
        }
        if (r.completed()) {
            problems.addAll(exposed(new Board(input.view(), catalog), new Board(engine.viewFor(r.end(), seat), catalog)));
        }
        return new Rehearsal(problems, shortfalls, r.end(), r.completed());
    }

    /** Mean evaluator score at the round's end over {@code samples} deals of the hidden information. */
    public double score(RoundPlan plan, SeatInput input, SeatMemory memory, int samples) {
        double sum = 0;
        int n = 0;
        for (int i = 0; i < samples; i++) {
            long seed = gameSeed ^ ((input.seq() * 977 + i) * 0x9E3779B97F4A7C15L);
            GameState start = Determinizer.sample(input.view(), catalog, memory, seed);
            Rollout.Result r = run(start, memory, new PlanFollower(seat, catalog, gameSeed, new PlanExecutor(plan)), true, seed);
            if (r.completed()) {
                sum += r.score() + toned(r.end());
                n++;
            }
        }
        return n == 0 ? Double.NEGATIVE_INFINITY : sum / n;
    }

    /**
     * What to add to the score of a game that is over, played for points. A few deals are a small
     * sample: one that ended because of the card on or off the Event deck, "The End Draws Near"
     * ({@code WIN-BG-070}, {@code WIN-BG-120}) or a Stage III card that lets a Special Victory count
     * ({@code WIN-BG-060}), decided between plans that had nothing to do with it.
     */
    private double toned(GameState end) {
        Board b = new Board(engine.viewFor(end, seat), catalog);
        if (!b.wonByPoints() || !(b.top().orElse(null) instanceof Frame.GameOverFrame over)) {
            return 0;
        }
        double decided = evaluator.score(b, seat).terms().get("gameOver");
        return Math.signum(decided) * (over.resolution() instanceof VictoryResolution.Normal ? DECIDED : LUCK) - decided;
    }

    private Rollout.Result run(GameState start, SeatMemory memory, Bot me, boolean opponentsAct, long seed) {
        Map<PlayerId, Bot> bots = new HashMap<>();
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        for (PlayerId p : start.players().keySet()) {
            Bot reflex = new ReflexBot(p, catalog, PolicyProfile.DEFAULT, seed, new PlaybookOrderPlanner());
            bots.put(p, p.equals(seat) ? me : opponentsAct ? reflex : new Idle(reflex));
            memories.put(p, p.equals(seat) ? memory : SeatMemory.fresh(p));
        }
        return rollout.play(start, seat, bots, memories, Rollout.Horizon.roundEnd(), STEP_CAP);
    }

    /** Bases the round leaves without a unit in their area while an enemy could land there. */
    static List<String> exposed(Board before, Board after) {
        List<String> out = new ArrayList<>();
        for (Base base : ScenarioAims.lastChance(before, before.me()) ? List.<Base>of() : after.basesOf(after.me())) {
            if (!after.unitsOf(after.me(), base.planet(), base.areaIndex()).isEmpty()) {
                continue;
            }
            int reach = enemiesInReach(after, base.planet());
            if (reach > 0) {
                out.add("the round ends with no unit guarding your base on " + base.planet().name() + "/" + base.areaIndex()
                        + ", and " + reach + " enemy units can reach it");
            }
        }
        for (UnitLocation.InArea area : ScenarioAims.keeps(after, after.me())) {
            if (after.unitsOf(after.me(), area.planet(), area.areaIndex()).isEmpty()
                    && !before.unitsOf(before.me(), area.planet(), area.areaIndex()).isEmpty() && enemiesInReach(after, area.planet()) > 0) {
                out.add("the round ends with nobody in area " + area.areaIndex() + " of " + area.planet().name() + ", which you have to hold");
            }
        }
        return out;
    }

    /** Enemy units on {@code planet} or able to land there this round. */
    public static int enemiesInReach(Board b, PlanetId planet) {
        return ThreatMap.forPlayer(b, b.me()).at(planet).units();
    }

    /** Takes its turns without doing anything with them: every order becomes an Event card. */
    private record Idle(Bot reflex) implements Bot {
        @Override
        public PlayerId seat() {
            return reflex.seat();
        }

        @Override
        public Decision decide(SeatInput input, SeatMemory memory) {
            Cluster cluster = DecisionRouter.classify(input.view(), input.legal()).cluster();
            if (cluster == Cluster.EXECUTION_EXECUTE_OR_EVENT) {
                for (Command c : input.legal()) {
                    if (c instanceof Command.TakeEventCardOption) {
                        return Decision.of(c, cluster, "idle");
                    }
                }
            }
            return reflex.decide(input, memory);
        }
    }
}
