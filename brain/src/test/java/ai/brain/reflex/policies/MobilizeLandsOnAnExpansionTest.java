package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.command.Command;
import engine.state.Frame;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The property behind issue ui-browser#69: a Mobilize opened on a planet we hold nothing on is an
 * arrival — its whole point is to land units, and the Build waiting below it founds a base only if
 * they arrive ({@code BLD-BG-120}, the {@code EXPAND_FOUND_BASE} play). So while movement is still
 * offered the step must not pass, whatever the areas there are worth and whichever of them our
 * units may enter ({@code AreaDef} restrictions, {@code MOB-BG-030}'s unit limits). An arrival on a
 * planet the enemy holds is an assault, not an expansion — declining that battle is a different
 * decision and this property says nothing about it.
 */
class MobilizeLandsOnAnExpansionTest {

    @Test
    void anArrivalMovesSomethingRatherThanPassing() {
        AtomicInteger arrivals = new AtomicInteger();
        for (long seed : new long[] {11, 12, 13, 17, 23}) {
            try {
                play(seed, arrivals);
            } catch (IllegalStateException stalled) {
                // Some seeds reach a position where the engine offers nobody a command (a Stage III
                // Leadership choice, or Setup's starting forces). That is a defect of its own, not
                // this property's: everything played before it still had to satisfy the assertion.
                if (!stalled.getMessage().startsWith("stalled at")) {
                    throw stalled;
                }
            }
        }
        assertTrue(arrivals.get() > 0, "no arrival Mobilize occurred in any sampled game — the test proves nothing");
    }

    private static void play(long seed, AtomicInteger arrivals) {
        Games.playUntil(seed, true, s -> false, 4000, (state, seat, input, memory, decision) -> {
            Frame.MobilizeFrame frame = state.flow().stack().isEmpty()
                    || !(state.flow().stack().get(0) instanceof Frame.MobilizeFrame m) ? null : m;
            if (frame == null || !frame.movedThisOrder().isEmpty()) {
                return; // only the first move of the order: after that the planet is no longer empty
            }
            Board b = new Board(input.view(), Games.CATALOG);
            // An expansion, not an assault: nothing of ours there yet and nothing of theirs to
            // fight. Declining a battle we would lose is a different decision entirely.
            boolean arrival = b.unitsOf(seat, frame.planet()).isEmpty()
                    && b.baseOf(seat, frame.planet()).isEmpty()
                    && b.enemyUnitsOn(frame.planet()).isEmpty()
                    && !b.hasEnemyBaseOn(frame.planet());
            boolean canMove = input.legal().stream()
                    .anyMatch(c -> c instanceof Command.MoveUnit || c instanceof Command.TransportUnit);
            if (!arrival || !canMove) {
                return;
            }
            arrivals.incrementAndGet();
            assertNotEquals(Command.PassMobilizeStep.class, decision.command().getClass(),
                    () -> "seed " + seed + ": passed the arrival on " + frame.planet().name()
                            + " with movement still offered");
        });
    }
}
