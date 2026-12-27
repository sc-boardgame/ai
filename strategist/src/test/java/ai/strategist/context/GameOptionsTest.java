package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.seat.SeatMemory;
import engine.state.Frame;
import engine.state.PlayerId;
import engine.state.Variant;
import org.junit.jupiter.api.Test;

/** The strategist is told what the optional rules of this game change, and nothing that they switch off. */
class GameOptionsTest {

    private static Board firstPlanning(int players, Variant... options) {
        Games.Position pos = Games.playUntil(Games.newGame(3, true, players, options), 3,
                s -> Games.topIs(s, Frame.PlanningFrame.class), Integer.MAX_VALUE, (state, seat, input, memory, decision) -> {
                });
        return new Board(Games.ENGINE.viewFor(pos.state(), Games.P1), Games.CATALOG);
    }

    @Test
    void aGameWithoutOptionsSaysNothing() {
        assertEquals("", GameOptions.describe(firstPlanning(2)));
    }

    @Test
    void teamPlayNamesTheTeammateAndCountsPointsTogether() {
        Board b = firstPlanning(4, Variant.TEAM_PLAY);
        assertEquals(new PlayerId("player3"), b.teammate(Games.P1).orElseThrow());
        assertTrue(GameOptions.describe(b).contains("player3 is your teammate"));
        assertFalse(b.opponents().contains(new PlayerId("player3")));
        String beliefs = new ReportBuilder(Games.CATALOG).beliefs(b, SeatMemory.fresh(Games.P1));
        assertTrue(beliefs.contains("Conquest pace"), beliefs);
    }

    @Test
    void nothingAboutPointsWhereOnlyEliminationWins() {
        for (Variant mode : new Variant[] {Variant.GALACTIC_CONQUEST, Variant.SURVIVAL}) {
            Board b = firstPlanning(2, mode);
            assertTrue(b.wonByEliminationOnly());
            assertTrue(GameOptions.describe(b).contains("Nobody gains conquest points"));
            String beliefs = new ReportBuilder(Games.CATALOG).beliefs(b, SeatMemory.fresh(Games.P1));
            assertFalse(beliefs.contains("Conquest pace") || beliefs.contains("The End Draws Near"), beliefs);
        }
    }
}
