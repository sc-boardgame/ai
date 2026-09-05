package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import engine.ReduceResult;
import engine.state.Frame;
import engine.state.PlayerId;
import org.junit.jupiter.api.Test;

class ShoppingSearchTest {

    @Test
    void buildPurchasesAreSearchedAndAccepted() {
        Games.Position pos = Games.playUntil(5, false, s -> Games.topIs(s, Frame.BuildFrame.class));
        PlayerId actor = pos.whoMayAct();
        TacticalBot.Budget budget = new TacticalBot.Budget(2, 120, 0, 0, 0, 0, 0, 3, 2);
        TacticalBot bot = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 5, budget);
        SeatInput in = pos.inputFor(actor);
        Decision d = bot.decide(in, pos.memories().get(actor));
        assertTrue(in.legal().size() < 2 || d.provider().equals("tactician.shopping"), d.provider());
        assertTrue(Games.ENGINE.reduce(pos.state(), d.command()) instanceof ReduceResult.Reduced, d.command().toString());
        Decision again = new TacticalBot(actor, Games.CATALOG, PolicyProfile.DEFAULT, 5, budget).decide(in, pos.memories().get(actor));
        assertEquals(d.command(), again.command());
    }
}
