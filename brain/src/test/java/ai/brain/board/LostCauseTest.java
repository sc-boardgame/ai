package ai.brain.board;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LostCauseTest {

    private static boolean suspected(GameState state, PlayerId seat) {
        return LostCause.suspected(board(state, seat));
    }

    private static Board board(GameState state, PlayerId seat) {
        return new Board(Games.ENGINE.viewFor(state, seat), Games.CATALOG);
    }

    /** The board as {@code round} begins, or empty if the game was over by then. */
    private static GameState round(GameState start, long seed, int round) {
        return Games.playUntil(start, seed, s -> Games.topIs(s, Frame.PlanningFrame.class) && s.flow().round() == round, Integer.MAX_VALUE,
                (state, seat, input, memory, decision) -> { }).state();
    }

    @Test
    void whoHasAQuarterOfTheArmyAndFewerBasesIsAskedEvenWithMorePoints() {
        GameState lost = round(Games.newGame(1, true), 1, 6);
        assertTrue(board(lost, Games.P1).conquestPoints(Games.P1) > board(lost, Games.P1).conquestPoints(Games.P2));
        assertTrue(suspected(lost, Games.P1));
        assertFalse(suspected(lost, Games.P2));
    }

    @Test
    void whoIsHopelesslyBehindOnPointsIsAskedInSpiteOfAnEqualArmy() {
        GameState lost = round(Games.newGame(6, true), 6, 4);
        assertTrue(suspected(lost, Games.P1));
        assertFalse(suspected(lost, Games.P2));
    }

    @Test
    void nobodyIsAskedInACloseGameOrBeforeTheMiddleOfIt() {
        GameState close = round(Games.newGame(2, true), 2, 6);
        GameState early = round(Games.newGame(7, true), 7, 3);
        for (PlayerId p : List.of(Games.P1, Games.P2)) {
            assertFalse(suspected(close, p));
            assertFalse(suspected(early, p), "twice the army, but only round 3");
        }
    }

    @Test
    void neverWhileATeammatePlaysOn() {
        GameState teams = round(Games.newGame(3, true, 4, Variant.TEAM_PLAY), 3, 4);
        assertTrue(teams.flow().round() == 4);
        teams.flow().turnOrder().forEach(p -> assertFalse(suspected(teams, p)));
    }
}
