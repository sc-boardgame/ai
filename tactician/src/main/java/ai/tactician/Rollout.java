package ai.tactician;

import ai.brain.board.Board;
import ai.brain.eval.Evaluator;
import ai.brain.reflex.CommandKinds;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.Engine;
import engine.ReduceResult;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.event.Event;
import engine.query.ScenarioQuery;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.OrderId;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Plays a sampled state forward with a bot per seat until a horizon, then scores the position for
 * one seat with the {@link Evaluator} (docs/architecture.md §5.4, "flat Monte Carlo over
 * determinizations"). A refused command falls back to the first offered one; an engine exception
 * or a stall ends the playout early and marks it incomplete so the caller can discard it.
 */
public final class Rollout {

    public record Result(double score, int steps, boolean completed, GameState end) {
    }

    /** Where a playout stops. */
    public interface Horizon {
        boolean reached(GameState state, List<Event> lastEvents);

        /** Until the frames resolving {@code order} (Mobilize/Build/Research/Battle) have all popped. */
        static Horizon orderResolved(OrderId order) {
            return (state, events) -> state.flow().stack().stream().noneMatch(f -> switch (f) {
                case Frame.MobilizeFrame m -> m.order().equals(order);
                case Frame.BuildFrame b -> b.order().equals(order);
                case Frame.ResearchFrame r -> r.order().equals(order);
                case Frame.BattleFrame bt -> bt.order().equals(order);
                default -> false;
            });
        }

        /** Until the next Planning phase begins (past Regrouping, where control and points are scored). */
        static Horizon roundEnd() {
            return (state, events) -> events.stream().anyMatch(e -> e instanceof Event.PlanningPhaseBegan);
        }

        static Horizon either(Horizon a, Horizon b) {
            return (state, events) -> a.reached(state, events) || b.reached(state, events);
        }
    }

    private final Engine engine;
    private final Catalog catalog;
    private final Evaluator evaluator;

    public Rollout(Engine engine, Catalog catalog, Evaluator evaluator) {
        this.engine = engine;
        this.catalog = catalog;
        this.evaluator = evaluator;
    }

    /**
     * @param bots     the player for every seat (the seat under evaluation plays its candidate stance)
     * @param memories each seat's memory at the start; opponents' are usually fresh
     */
    public Result play(GameState start, PlayerId me, Map<PlayerId, Bot> bots, Map<PlayerId, SeatMemory> memories,
                       Horizon horizon, int stepCap) {
        GameState state = start;
        Map<PlayerId, SeatMemory> mem = new HashMap<>(memories);
        int steps = 0;
        boolean completed = false;
        try {
            outer:
            while (steps < stepCap) {
                if (isOver(state)) {
                    completed = true;
                    break;
                }
                boolean acted = false;
                for (PlayerId seat : ScenarioQuery.withUnplayedOvermind(state, state.flow().turnOrder())) {
                    Bot bot = bots.get(seat);
                    if (bot == null) {
                        continue;
                    }
                    List<Command> legal = CommandKinds.choices(engine.legalCommands(state, seat));
                    if (CommandKinds.waits(legal)) {
                        continue;
                    }
                    SeatInput input = new SeatInput(engine.viewFor(state, seat), legal, 1_000_000L + steps);
                    Decision decision = bot.decide(input, mem.getOrDefault(seat, SeatMemory.fresh(seat)));
                    Command command = decision.command();
                    ReduceResult result = engine.reduce(state, command);
                    if (!(result instanceof ReduceResult.Reduced)) {
                        command = legal.get(0);
                        result = engine.reduce(state, command);
                        if (!(result instanceof ReduceResult.Reduced)) {
                            break outer;
                        }
                    }
                    ReduceResult.Reduced reduced = (ReduceResult.Reduced) result;
                    state = reduced.state();
                    SeatMemory before = mem.getOrDefault(seat, SeatMemory.fresh(seat));
                    // afterDecision keeps the plan order a token stands for with the token.
                    SeatMemory next = command == decision.command() ? before.afterDecision(decision) : before.afterCommand(command);
                    mem.put(seat, next);
                    for (Event e : reduced.events()) {
                        for (Map.Entry<PlayerId, SeatMemory> m : mem.entrySet()) {
                            m.setValue(m.getValue().afterEvent(EventRedactor.redact(e, m.getKey())));
                        }
                    }
                    steps++;
                    acted = true;
                    if (horizon.reached(state, reduced.events())) {
                        completed = true;
                        break outer;
                    }
                    break;
                }
                if (!acted) {
                    break; // stall
                }
            }
        } catch (RuntimeException e) {
            completed = false;
        }
        double score = evaluator.score(new Board(engine.viewFor(state, me), catalog), me).total();
        return new Result(score, steps, completed, state);
    }

    /** The evaluator's score of {@code state} for {@code me}, as a rollout would report it at its horizon. */
    public double scoreOf(GameState state, PlayerId me) {
        return evaluator.score(new Board(engine.viewFor(state, me), catalog), me).total();
    }

    private static boolean isOver(GameState state) {
        return !state.flow().stack().isEmpty() && state.flow().stack().get(0) instanceof Frame.GameOverFrame;
    }
}
