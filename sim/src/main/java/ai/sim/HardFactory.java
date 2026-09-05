package ai.sim;

import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Bot;
import ai.brain.seat.DecisionRng;
import ai.strategist.NullStrategist;
import ai.strategist.PlanRequest;
import ai.strategist.Strategist;
import ai.strategist.client.InProcessStrategistClient;
import ai.strategist.context.ContextBuilder;
import ai.strategist.hard.HardSeat;
import ai.strategist.plan.Scheduler;
import ai.strategist.plan.ThinkingClock;
import ai.tactician.TacticalBot;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.util.Optional;

/**
 * Builds Hard-tier seats for the arena (docs/architecture.md §5.8): a {@link TacticalBot} under a
 * {@link HardSeat} bound in process to a {@link Scheduler} over the given strategist — a
 * {@code RecordedStrategist} for regression runs, {@link NullStrategist} to measure the tier's
 * mechanics without a model. One scheduler per game (seed); seats are keyed by id inside it.
 */
public final class HardFactory implements Arena.BotFactory {

    private final String name;
    private final Optional<PolicyProfile> profile;
    private final Strategist strategist;
    private final TacticalBot.Budget budget;
    private final java.util.Map<Long, Scheduler> schedulers = new java.util.concurrent.ConcurrentHashMap<>();
    private final ContextBuilder context;

    public HardFactory(String name, Optional<PolicyProfile> profile, Strategist strategist, Catalog catalog, TacticalBot.Budget budget) {
        this.name = name;
        this.profile = profile;
        this.budget = budget;
        this.strategist = strategist;
        this.context = new ContextBuilder(catalog);
    }

    /** Hard mechanics with no model behind them: the scripted defaults do the planning. */
    public static HardFactory withoutStrategist(Catalog catalog) {
        return new HardFactory("hard:null", Optional.of(PolicyProfile.DEFAULT), NullStrategist.INSTANCE, catalog, TacticalBot.Budget.MEDIUM);
    }

    public static HardFactory over(String name, Strategist strategist, Catalog catalog) {
        return new HardFactory(name, Optional.of(PolicyProfile.DEFAULT), strategist, catalog, TacticalBot.Budget.MEDIUM);
    }

    /** The scheduler of the game played with {@code seed}: one per game, so round budgets and plan keys never cross games. */
    public Scheduler scheduler(long seed) {
        return schedulers.computeIfAbsent(seed, s -> new Scheduler(strategist, report -> new PlanRequest(report, context.prompt(report))));
    }

    @Override
    public Bot create(PlayerId seat, Catalog catalog, long seed) {
        PolicyProfile p = profile.orElseGet(() -> PolicyProfile.random(DecisionRng.of(seed, seat, -1)));
        return new HardSeat(seat, catalog, p, new InProcessStrategistClient(scheduler(seed)), "arena-" + seed, ThinkingClock.normal(),
                planner -> new TacticalBot(seat, catalog, p, seed, planner, budget));
    }

    @Override
    public String name() {
        return name;
    }
}
