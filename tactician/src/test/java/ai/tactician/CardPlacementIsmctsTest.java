package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import engine.command.Command;
import engine.state.BattleStep;
import engine.state.Frame;
import engine.state.PlayerId;
import org.junit.jupiter.api.Test;

class CardPlacementIsmctsTest {

    @Test
    void choosesALegalPlacementDeterministically() {
        Games.Position pos = Games.playUntil(3, false, s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f
                && f.step() == BattleStep.PLACE_COMBAT_CARDS, 6000);
        if (!(pos.state().flow().stack().get(0) instanceof Frame.BattleFrame)) {
            return;
        }
        PlayerId actor = pos.whoMayAct();
        SeatInput in = pos.inputFor(actor);
        if (in.legal().stream().noneMatch(c -> c instanceof Command.PlaceStandardCard)) {
            return;
        }
        TacticalBot.Budget budget = new TacticalBot.Budget(2, 120, 3, 2, 2, 1, 6);
        Decision d = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 3, budget).decide(in, pos.memories().get(actor));
        assertEquals("tactician.ismcts", d.provider());
        assertTrue(in.legal().contains(d.command()));
        Decision again = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 3, budget).decide(in, pos.memories().get(actor));
        assertEquals(d.command(), again.command());
    }
}
