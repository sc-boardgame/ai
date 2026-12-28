package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionRouter;
import engine.command.Command;
import engine.state.OrderType;
import engine.state.Player;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** By rule too, an Event card in play is used when its moment comes: declining was the answer to every offer once. */
class EventCardsInPlayTest {

    private record Offer(Command taken, Cluster cluster, List<Command> legal, Player mine) {
        boolean has(Class<? extends Command> kind) {
            return legal.stream().anyMatch(kind::isInstance);
        }
    }

    /** Every decision of a few whole games that offered one of these commands; the engine accepted each answer. */
    private static final List<Offer> OFFERS = play();

    private static List<Offer> play() {
        List<Offer> out = new ArrayList<>();
        for (long seed = 1; seed <= 60; seed++) {
            Games.playUntil(seed, seed % 2 == 0, s -> false, Integer.MAX_VALUE, (state, seat, input, memory, d) -> {
                Offer o = new Offer(d.command(), DecisionRouter.classify(input.view(), input.legal()).cluster(), input.legal(), state.players().get(seat));
                if (o.has(Command.UsePreemptiveAction.class) || o.has(Command.UseUnexpectedAction.class) || o.has(Command.UseDoubleTime.class)
                        || o.has(Command.UseProgressiveStrategy.class) || o.has(Command.UseSpecializedStrategy.class) || o.has(Command.UseRetreatEventCard.class)) {
                    out.add(o);
                }
            });
        }
        return out;
    }

    private static List<Offer> offering(Class<? extends Command> kind) {
        List<Offer> out = OFFERS.stream().filter(o -> o.has(kind)).toList();
        assertFalse(out.isEmpty(), "no game offered " + kind.getSimpleName());
        return out;
    }

    @Test
    void theExtraOrderIsPlaced() {
        for (Class<? extends Command> kind : List.of(Command.UsePreemptiveAction.class, Command.UseUnexpectedAction.class)) {
            assertTrue(offering(kind).stream().anyMatch(o -> kind.isInstance(o.taken())), kind.getSimpleName());
        }
    }

    @Test
    void doubleTimeIsForAnOrderThatTooFewWorkersAreLeftFor() {
        List<Offer> used = offering(Command.UseDoubleTime.class).stream().filter(o -> o.taken() instanceof Command.UseDoubleTime).toList();
        assertFalse(used.isEmpty());
        for (Offer o : used) {
            assertTrue(o.mine().workerPool().available() < 2 && !o.mine().workerPool().working().isEmpty(), o.mine().workerPool().toString());
            assertTrue(((Command.UseDoubleTime) o.taken()).order().type() != OrderType.MOBILIZE);
        }
    }

    @Test
    void aStrategyCardIsUsedEveryRound() {
        for (Class<? extends Command> kind : List.of(Command.UseProgressiveStrategy.class, Command.UseSpecializedStrategy.class)) {
            assertTrue(offering(kind).stream().allMatch(o -> kind.isInstance(o.taken())), kind.getSimpleName());
        }
    }

    @Test
    void theRetreatCardDoesNotTurnTheStartOfABattleIntoARetreat() {
        offering(Command.UseRetreatEventCard.class).forEach(o -> assertEquals(Cluster.BATTLE_START_ABILITIES, o.cluster()));
    }
}
