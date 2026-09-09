package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.seat.Candidate;
import engine.command.Command;
import engine.state.BattleSide;
import engine.state.Frame;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * When no card in our hand can turn a skirmish — the opponent's weakest matching card still
 * destroys our front-line unit and our strongest card still does not destroy his ({@link
 * SkirmishOutlook}) — the best card is wasted there. The properties: at such a placement the
 * highest-ranked card is the one our army has the least use for ({@link BattlePolicy#armyWorth})
 * and the decision says so; at every other placement the best matching card still ranks first.
 */
class BattleSacrificesInAHopelessSkirmishTest {

    @Test
    void theLeastUsefulCardGoesWhereNoCardCanWin() {
        AtomicInteger hopeless = new AtomicInteger();
        AtomicInteger open = new AtomicInteger();
        for (long seed = 1; seed <= 24; seed++) {
            for (boolean broodWar : new boolean[] {false, true}) {
                try {
                    play(seed, broodWar, hopeless, open);
                } catch (IllegalStateException stalled) {
                    if (!stalled.getMessage().startsWith("stalled at")) {
                        throw stalled;
                    }
                }
            }
        }
        assertTrue(hopeless.get() > 0, "no hopeless skirmish met a card placement — the test proves nothing");
        assertTrue(open.get() > 0, "no open skirmish met a card placement — the test proves nothing");
    }

    private static void play(long seed, boolean broodWar, AtomicInteger hopeless, AtomicInteger open) {
        Games.playUntil(seed, broodWar, s -> false, 4000, (state, seat, input, memory, decision) -> {
            // The view's frame, not the full state's: the opponent's face-down card is blank there,
            // and the policy judged the skirmish from exactly that.
            if (!(input.view().state().flow().stack().get(0) instanceof Frame.BattleFrame battle)
                    || !(decision.command() instanceof Command.PlaceStandardCard placed)) {
                return;
            }
            Board b = new Board(input.view(), Games.CATALOG);
            BattleSide side = BattlePolicy.sideOf(b, battle);
            Candidate top = null;
            double least = Double.POSITIVE_INFINITY;
            for (Candidate c : decision.candidates()) {
                if (c.command() instanceof Command.PlaceStandardCard p && p.skirmishIndex() == placed.skirmishIndex()) {
                    least = Math.min(least, BattlePolicy.armyWorth(b, p.card()));
                    top = top == null || c.score() > top.score() ? c : top;
                }
            }
            if (top == null) {
                return;
            }
            String where = "seed " + seed + (broodWar ? " bw" : "") + " " + seat + " skirmish " + placed.skirmishIndex();
            if (SkirmishOutlook.hopeless(b, battle, placed.skirmishIndex(), side)) {
                hopeless.incrementAndGet();
                assertEquals(BattlePolicy.SACRIFICE, decision.provider(), where);
                double worst = least;
                Candidate first = top;
                assertEquals(worst, BattlePolicy.armyWorth(b, ((Command.PlaceStandardCard) first.command()).card()),
                        () -> where + ": the top-ranked card is not the least useful one: " + decision.candidates());
            } else {
                open.incrementAndGet();
                assertEquals(BattlePolicy.NAME, decision.provider(), where);
            }
        });
    }
}
