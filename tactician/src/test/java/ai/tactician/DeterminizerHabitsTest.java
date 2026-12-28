package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.belief.OpponentOrderHabits;
import ai.brain.fixtures.Games;
import ai.brain.seat.SeatMemory;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.OrderId;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.PlayerView;
import engine.view.RedactedEvent;
import org.junit.jupiter.api.Test;

/**
 * A player who has revealed Research after Research is sampled Researching: the determinizer's
 * prior for his face-down tokens follows {@link OpponentOrderHabits} ({@code EXEC-BG-030} makes
 * every reveal public), and the sample still redacts back to the view.
 */
class DeterminizerHabitsTest {

    @Test
    void anOpponentsRevealedHabitsShiftHisSampledTokens() {
        Games.Position pos = Games.playUntil(5, false, s -> s.flow().stack().get(0) instanceof Frame.PlanningFrame f
                && s.orders().size() >= 3);
        PlayerId viewer = Games.P1;
        PlayerId opponent = Games.P2;
        PlayerView view = Games.ENGINE.viewFor(pos.state(), viewer);
        SeatMemory plain = pos.memories().get(viewer);
        OpponentOrderHabits habits = OpponentOrderHabits.NONE;
        for (int i = 0; i < 12; i++) {
            habits = habits.afterEvent(new RedactedEvent.OrderRevealed(opponent, OrderType.RESEARCH, new PlanetId("char"), false));
        }
        SeatMemory habitual = new SeatMemory(plain.seat(), plain.round(), plain.ownOrders(), plain.revealed(),
                plain.revealedThisRound(), plain.cards(), habits, plain.battles(), plain.beforeMoves());

        int tokens = 0;
        int researchPlain = 0;
        int researchHabitual = 0;
        for (long seed = 1; seed <= 60; seed++) {
            GameState a = Determinizer.sample(view, Games.CATALOG, plain, seed);
            GameState b = Determinizer.sample(view, Games.CATALOG, habitual, seed);
            assertEquals(view.orderStacks(), Games.ENGINE.viewFor(b, viewer).orderStacks(), "the sample still redacts to the view");
            for (OrderId id : a.orders().keySet()) {
                if (id.owner().equals(opponent)) {
                    tokens++;
                    researchPlain += id.type() == OrderType.RESEARCH ? 1 : 0;
                }
            }
            for (OrderId id : b.orders().keySet()) {
                if (id.owner().equals(opponent) && id.type() == OrderType.RESEARCH) {
                    researchHabitual++;
                }
            }
        }
        assertTrue(tokens > 0, "the opponent has face-down tokens on the board");
        assertTrue(researchHabitual > researchPlain,
                "Research sampled " + researchHabitual + " times with the habit against " + researchPlain + " without, of " + tokens);
        assertTrue(researchHabitual * 2 > tokens, "twelve reveals against a pseudo-count of six: Research is now the majority");
    }
}
