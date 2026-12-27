package ai.brain.belief;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.seat.SeatMemory;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.pcollections.TreePVector;

/**
 * {@code EXEC-BG-030}: every reveal is public, so a seat may count what each player has shown
 * over the game — the one thing about face-down tokens the redacted view lets it learn — and the
 * determinizer's prior for that player leans toward it ({@link OrderPriors#weight(OrderPriors.Context,
 * OrderType, Map, double)}).
 */
class OpponentOrderHabitsTest {

    private static final PlayerId ME = new PlayerId("player1");
    private static final PlayerId THEM = new PlayerId("player2");
    private static final PlanetId CHAR = new PlanetId("char");

    private static RedactedEvent reveal(PlayerId owner, OrderType type) {
        return new RedactedEvent.OrderRevealed(owner, type, CHAR, false);
    }

    @Test
    void countsEveryPlayersRevealsAcrossRoundsAndNeverResets() {
        SeatMemory m = SeatMemory.fresh(ME)
                .afterEvent(reveal(THEM, OrderType.RESEARCH))
                .afterEvent(reveal(THEM, OrderType.RESEARCH))
                .afterEvent(reveal(ME, OrderType.BUILD))
                .afterEvent(new RedactedEvent.PlanningPhaseBegan(1, ME, TreePVector.empty(), TreePVector.empty()))
                .afterEvent(reveal(THEM, OrderType.MOBILIZE));
        assertEquals(0, m.revealedThisRound().size() - 1, "the per-round list restarted with the new round");
        assertEquals(Map.of(OrderType.RESEARCH, 2, OrderType.MOBILIZE, 1), m.habits().of(THEM));
        assertEquals(Map.of(OrderType.BUILD, 1), m.habits().of(ME));
        assertEquals(3, m.habits().total(THEM));
        assertTrue(m.habits().of(new PlayerId("player3")).isEmpty());
    }

    @Test
    void anUnknownPlayerGetsExactlyTheTable() {
        OrderPriors priors = OrderPriors.bundled();
        for (OrderPriors.Context c : OrderPriors.Context.values()) {
            double row = priors.weight(c, OrderType.BUILD) + priors.weight(c, OrderType.MOBILIZE) + priors.weight(c, OrderType.RESEARCH);
            for (OrderType t : new OrderType[] {OrderType.BUILD, OrderType.MOBILIZE, OrderType.RESEARCH}) {
                assertEquals(priors.weight(c, t) / row, priors.weight(c, t, Map.of(), OrderPriors.DEFAULT_PSEUDO_COUNT), 1e-12);
            }
        }
    }

    @Test
    void aHabitPullsThePriorTowardWhatWasRevealedWithoutEverRulingATypeOut() {
        OrderPriors priors = OrderPriors.bundled();
        OrderPriors.Context base = OrderPriors.Context.BASE;
        Map<OrderType, Integer> researcher = Map.of(OrderType.RESEARCH, 8);
        double plain = priors.weight(base, OrderType.RESEARCH, Map.of(), OrderPriors.DEFAULT_PSEUDO_COUNT);
        double habitual = priors.weight(base, OrderType.RESEARCH, researcher, OrderPriors.DEFAULT_PSEUDO_COUNT);
        assertTrue(habitual > plain, habitual + " > " + plain);
        assertTrue(habitual > 0.5, "eight Research reveals against a pseudo-count of six: mostly Research now");
        double build = priors.weight(base, OrderType.BUILD, researcher, OrderPriors.DEFAULT_PSEUDO_COUNT);
        assertTrue(build > 0, "a type never revealed keeps the table's share");
        double sum = build + habitual + priors.weight(base, OrderType.MOBILIZE, researcher, OrderPriors.DEFAULT_PSEUDO_COUNT);
        assertEquals(1.0, sum, 1e-12);
    }
}
