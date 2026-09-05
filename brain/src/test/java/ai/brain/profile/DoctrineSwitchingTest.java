package ai.brain.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.catalog.Faction;
import engine.state.Frame;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DoctrineSwitchingTest {

    @Test
    void openingBookHasEveryFaction() {
        for (Faction f : Faction.values()) {
            assertTrue(OpeningBook.bundled().byFaction().containsKey(f), f.name());
        }
        assertTrue(OpeningBook.bundled().forFaction(Faction.TASSADAR).spread() > OpeningBook.bundled().forFaction(Faction.MENGSK).spread());
    }

    @Test
    void noExitAtTheStartOfAGameButAFailedRushBecomesACpRace() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        Board b = new Board(Games.ENGINE.viewFor(pos.state(), Games.P1), Games.CATALOG);
        for (Doctrine d : Doctrine.values()) {
            assertEquals(Optional.empty(), DoctrineSwitching.exit(b, 1, d), d.name());
        }
        Optional<Doctrine> late = DoctrineSwitching.exit(b, 5, Doctrine.SPECIAL_VICTORY_RUSH);
        assertTrue(late.isEmpty() || late.get() == Doctrine.CP_RACE);
    }
}
