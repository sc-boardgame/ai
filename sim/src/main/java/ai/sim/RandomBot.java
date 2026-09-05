package ai.sim;

import ai.brain.reflex.CommandKinds;
import ai.brain.router.Cluster;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.state.PlayerId;
import java.util.List;

/**
 * The baseline every milestone is measured against (docs/architecture.md §8, A1 acceptance):
 * uniform over the offered commands, never voluntarily destroying own material or undoing a step
 * unless nothing else is offered — the same policy as the A0 bench spike.
 */
public final class RandomBot implements Bot {

    public static final Arena.BotFactory FACTORY = new Arena.BotFactory() {
        @Override
        public Bot create(PlayerId seat, engine.catalog.Catalog catalog, long seed) {
            return new RandomBot(seat, seed);
        }

        @Override
        public String name() {
            return "random";
        }
    };

    private final PlayerId seat;
    private final long seed;

    public RandomBot(PlayerId seat, long seed) {
        this.seat = seat;
        this.seed = seed;
    }

    @Override
    public PlayerId seat() {
        return seat;
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        DecisionRng rng = DecisionRng.of(seed, seat, input.seq());
        List<Command> filtered = input.legal().stream().filter(c -> {
            CommandKinds.Preference p = CommandKinds.preferenceOf(c);
            return p != CommandKinds.Preference.DESTROY && p != CommandKinds.Preference.UNDO;
        }).toList();
        List<Command> pool = filtered.isEmpty() ? input.legal() : filtered;
        return Decision.of(rng.pick(pool), Cluster.UNKNOWN, "random");
    }
}
