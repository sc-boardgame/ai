package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import engine.state.BattleStep;
import engine.state.Frame;
import engine.state.PlayerId;
import org.junit.jupiter.api.Test;

class BattleSearchTest {

    @Test
    void cardPlacementIsSearchedAndStaysLegal() {
        Games.Position pos = Games.playUntil(3, false, s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f
                && f.step() == BattleStep.PLACE_COMBAT_CARDS, 6000);
        if (!(pos.state().flow().stack().get(0) instanceof Frame.BattleFrame battle)) {
            return; // this seed produced no battle within the cap
        }
        PlayerId actor = pos.whoMayAct();
        TacticalBot bot = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 3, new TacticalBot.Budget(2, 120, 3, 2));
        SeatInput in = pos.inputFor(actor);
        Decision d = bot.decide(in, pos.memories().get(actor));
        assertTrue(in.legal().contains(d.command()), d.command().toString());
        if (d.provider().equals("tactician.battle")) {
            assertTrue(d.candidates().size() >= 2);
        }
        // Deterministic given the seed.
        Decision again = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 3, new TacticalBot.Budget(2, 120, 3, 2))
                .decide(in, pos.memories().get(actor));
        assertEquals(d.command(), again.command());
        assertEquals(battle.order(), ((Frame.BattleFrame) pos.state().flow().stack().get(0)).order());
    }
}
