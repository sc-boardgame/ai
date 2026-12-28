package ai.brain.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import engine.command.Command;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import org.junit.jupiter.api.Test;
import org.pcollections.TreePVector;

/** {@code PLAN-BG-030}: the view hides our own order types, so memory must carry them. */
class SeatMemoryTest {

    private static final PlayerId ME = new PlayerId("player1");
    private static final PlanetId CHAR = new PlanetId("char");
    private static final PlanetId TARSONIS = new PlanetId("tarsonis");

    @Test
    void remembersOwnPlacementsInCycleOrderAndForgetsThemOnReveal() {
        SeatMemory m = SeatMemory.fresh(ME)
                .afterEvent(new RedactedEvent.PlanningPhaseBegan(1, ME, TreePVector.empty(), TreePVector.empty()))
                .afterCommand(new Command.PlaceOrder(ME, OrderType.BUILD, CHAR, false))
                .afterCommand(new Command.PlaceOrder(ME, OrderType.MOBILIZE, CHAR, false))
                .afterCommand(new Command.PlaceOrder(ME, OrderType.RESEARCH, TARSONIS, false));
        assertEquals(1, m.round());
        assertEquals(3, m.ownOrders().size());
        assertEquals(OrderType.BUILD, m.ownOrdersOn(CHAR).get(0).type());
        assertEquals(1, m.ownOrdersOn(CHAR).get(0).cycle());
        assertEquals(OrderType.MOBILIZE, m.ownOrdersOn(CHAR).get(1).type());
        assertTrue(m.hasOwnOrder(TARSONIS, OrderType.RESEARCH));

        // EXEC-BG-030: revealing on char flips the top-most of our tokens there — the Mobilize.
        SeatMemory afterReveal = m.afterCommand(new Command.RevealOrder(ME, CHAR));
        assertEquals(OrderType.MOBILIZE, afterReveal.revealed().orElseThrow().type());
        assertEquals(1, afterReveal.ownOrdersOn(CHAR).size());
        assertEquals(OrderType.BUILD, afterReveal.ownOrdersOn(CHAR).get(0).type());

        // The matching redacted event only records the public reveal, never a second removal.
        SeatMemory afterEvent = afterReveal.afterEvent(new RedactedEvent.OrderRevealed(ME, OrderType.MOBILIZE, CHAR, false));
        assertEquals(afterReveal.ownOrders(), afterEvent.ownOrders());
        assertEquals(afterReveal.revealed(), afterEvent.revealed());
        assertEquals(1, afterEvent.revealedBy(ME).size());
        assertEquals(OrderType.MOBILIZE, afterEvent.lastRevealed().orElseThrow().type());
    }

    @Test
    void ignoresOtherPlayersAndResetsEachRound() {
        PlayerId other = new PlayerId("player2");
        SeatMemory m = SeatMemory.fresh(ME)
                .afterCommand(new Command.PlaceOrder(other, OrderType.BUILD, CHAR, false))
                .afterCommand(new Command.PlaceOrder(ME, OrderType.BUILD, CHAR, false))
                .afterEvent(new RedactedEvent.OrderRevealed(other, OrderType.BUILD, CHAR, false));
        assertEquals(1, m.ownOrders().size());
        assertEquals(1, m.revealedBy(other).size());
        SeatMemory next = m.afterEvent(new RedactedEvent.PlanningPhaseBegan(1, other, TreePVector.empty(), TreePVector.empty()));
        assertEquals(0, next.ownOrders().size());
        assertEquals(1, next.round());
    }

    @Test
    void attachesPlayInstancesToTheLatestMatchingPlacement() {
        SeatMemory m = SeatMemory.fresh(ME)
                .afterCommand(new Command.PlaceOrder(ME, OrderType.BUILD, CHAR, false))
                .withPlayInstance(CHAR, OrderType.BUILD, "EXPAND_FOUND_BASE#1");
        assertEquals("EXPAND_FOUND_BASE#1", m.ownOrders().get(0).playInstance().orElseThrow());
    }

    /** {@code VAR-BG-150}: each undo takes the memory back by one move, but not past what can't be undone. */
    @Test
    void forgetsMovesThatWereUndone() {
        PlayerId other = new PlayerId("player2");
        SeatMemory before = SeatMemory.fresh(ME)
                .afterEvent(new RedactedEvent.UndoPointSet(other))
                .afterEvent(new RedactedEvent.OrderRevealed(other, OrderType.BUILD, CHAR, false))
                .afterEvent(new RedactedEvent.UndoPointsCleared());
        SeatMemory one = before.afterEvent(new RedactedEvent.UndoPointSet(other))
                .afterEvent(new RedactedEvent.OrderRevealed(other, OrderType.MOBILIZE, TARSONIS, false));
        SeatMemory two = one.afterEvent(new RedactedEvent.UndoPointSet(other))
                .afterEvent(new RedactedEvent.OrderRevealed(other, OrderType.RESEARCH, TARSONIS, false));
        assertEquals(3, two.revealedBy(other).size());

        RedactedEvent undone = new RedactedEvent.MoveUndone(other);
        assertEquals(one, two.afterEvent(undone));
        assertEquals(before, two.afterEvent(undone).afterEvent(undone));
        assertEquals(before, two.afterEvent(undone).afterEvent(undone).afterEvent(undone));
    }
}
