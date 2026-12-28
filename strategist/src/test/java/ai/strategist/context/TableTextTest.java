package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.state.EventCardLocation;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.Skirmish;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** The chat knows every card that lies open, and none that does not. */
class TableTextTest {

    /** The text at the first position like this in one of a few games, the same whoever looks at it. */
    private static String at(Predicate<GameState> wanted) {
        for (long seed = 1; seed < 40; seed++) {
            GameState s = Games.playUntil(seed, true, g -> wanted.test(g) || Games.topIs(g, Frame.GameOverFrame.class)).state();
            if (wanted.test(s)) {
                String mine = seenBy(s, Games.P1);
                assertEquals(mine, seenBy(s, Games.P2), "nothing only one of them can see");
                return mine;
            }
        }
        throw new AssertionError("no such position");
    }

    private static String seenBy(GameState s, PlayerId seat) {
        return TableText.situation(new Board(Games.ENGINE.viewFor(s, seat), Games.CATALOG));
    }

    @Test
    void leadershipCards() {
        String text = at(s -> s.players().values().stream().anyMatch(p -> !p.leadershipCardsInPlayArea().isEmpty()));
        assertTrue(text.contains("\n  Leadership card ") && text.contains("Place in your play area"), text);
    }

    @Test
    void technologies() {
        String text = at(s -> s.players().values().stream().anyMatch(p -> !p.playAreaTechnologies().isEmpty()));
        assertTrue(text.matches("(?s).*\n {2}Technology in play [^:\n]+: \\w.*"), text);
    }

    @Test
    void eventCards() {
        String text = at(s -> s.eventCards().values().stream().anyMatch(c -> c.location() instanceof EventCardLocation.InPlayArea));
        assertTrue(text.matches("(?s).*\n {2}Event card in play [^:\n]+: \\w.*"), text);
    }

    @Test
    void theEndDrawsNear() {
        String text = at(s -> s.eventCards().values().stream().anyMatch(c -> c.location() instanceof EventCardLocation.InCommonPlayArea));
        assertTrue(text.contains("\"The End Draws Near\" cards on the table: 1"), text);
    }

    @Test
    void cardsInABattleOnceTheyAreShown() {
        String before = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f && !f.skirmishes().isEmpty()
                && f.skirmishes().stream().noneMatch(Skirmish::cardsRevealed)
                && f.skirmishes().stream().anyMatch(k -> k.attackerCards().standard().isPresent()));
        assertTrue(!before.contains("Cards shown"), before);
        String after = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f && f.skirmishes().stream().anyMatch(Skirmish::cardsRevealed));
        assertTrue(after.matches("(?s).*\nCards shown in skirmish \\d: player\\d \\w.*"), after);
    }
}
