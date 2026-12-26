package ai.sim;

import ai.brain.seat.Bot;
import ai.strategist.PlanRequest;
import ai.strategist.Strategist;
import ai.strategist.client.InProcessStrategistClient;
import ai.strategist.client.StrategistClient;
import ai.strategist.context.ContextBuilder;
import ai.strategist.plan.Scheduler;
import ai.strategist.seat.PlanSeat;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** The AI opponent in the arena: a {@link PlanSeat}, with a strategist in process or none at all. */
public final class PlanSeatFactory implements Arena.BotFactory {

    private final String name;
    private final Optional<Strategist> strategist;
    private final Map<Long, Scheduler> schedulers = new ConcurrentHashMap<>();
    private final List<PlanSeat> seats = new CopyOnWriteArrayList<>();

    private PlanSeatFactory(String name, Optional<Strategist> strategist) {
        this.name = name;
        this.strategist = strategist;
    }

    /** No model behind it: every round is played from the best plan written by rule. */
    public static PlanSeatFactory withoutStrategist() {
        return new PlanSeatFactory("ai", Optional.empty());
    }

    public static PlanSeatFactory over(String name, Strategist strategist) {
        return new PlanSeatFactory(name, Optional.of(strategist));
    }

    /** Every seat created so far, for reading what it chose. */
    public List<PlanSeat> seats() {
        return List.copyOf(seats);
    }

    @Override
    public Bot create(PlayerId seat, Catalog catalog, long seed) {
        StrategistClient client = strategist.<StrategistClient>map(s -> new InProcessStrategistClient(schedulers.computeIfAbsent(seed,
                k -> new Scheduler(s, r -> new PlanRequest(r, new ContextBuilder(catalog).prompt(r)))))).orElse(StrategistClient.NONE);
        PlanSeat bot = new PlanSeat(seat, catalog, seed, client, "arena-" + seed, Duration.ofSeconds(60));
        seats.add(bot);
        return bot;
    }

    @Override
    public String name() {
        return name;
    }
}
