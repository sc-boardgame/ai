package ai.brain.reflex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import engine.command.Command;
import engine.state.Flow;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePSet;

/**
 * docs/architecture.md §6.3: every sealed {@code Command} kind is classified, and the kind-based
 * table agrees with the instance switch's naming convention.
 */
class CommandKindsTest {

    @Test
    void everyCommandKindHasAPreference() {
        Class<?>[] kinds = Command.class.getPermittedSubclasses();
        assertEquals(121, kinds.length, "the engine's Command surface changed: re-check the reflex defaults");
        for (Class<?> kind : kinds) {
            CommandKinds.Preference p = CommandKinds.preferenceOfKind(kind.asSubclass(Command.class));
            String n = kind.getSimpleName();
            if (n.startsWith("Confirm")) {
                assertEquals(CommandKinds.Preference.CONFIRM, p, n);
            } else if (n.startsWith("Pass")) {
                assertEquals(CommandKinds.Preference.PASS, p, n);
            } else if (n.startsWith("Decline")) {
                assertEquals(CommandKinds.Preference.DECLINE, p, n);
            } else if (n.startsWith("Destroy")) {
                assertEquals(CommandKinds.Preference.DESTROY, p, n);
            } else if (n.startsWith("Unpair") || n.startsWith("Unassign") || n.startsWith("Unplace")) {
                assertEquals(CommandKinds.Preference.UNDO, p, n);
            } else {
                assertEquals(CommandKinds.Preference.ACT, p, n);
            }
        }
    }

    /** Somebody may react to the order just revealed: whoever revealed it waits, and does not tear down his own bases. */
    @Test
    void aSeatWaitsWhileAnotherPlayerMayReact() {
        GameState revealed = Games.playUntil(3, true, s -> Games.topIs(s, Frame.ExecutionFrame.class)
                && ((Frame.ExecutionFrame) s.flow().stack().get(0)).revealed().isPresent()).state();
        Frame.ExecutionFrame turn = (Frame.ExecutionFrame) revealed.flow().stack().get(0);
        PlayerId other = turn.current().equals(Games.P1) ? Games.P2 : Games.P1;
        assertFalse(CommandKinds.waits(Games.ENGINE.legalCommands(revealed, turn.current())));

        Flow flow = revealed.flow();
        GameState pending = new GameState(new Flow(flow.round(), flow.firstPlayer(), flow.turnOrder(), flow.stack().with(0,
                new Frame.ExecutionFrame(turn.current(), turn.revealed(), HashTreePSet.singleton(other)))), revealed.rng(), revealed.ruleset(),
                revealed.players(), revealed.planets(), revealed.routes(), revealed.units(), revealed.orders(), revealed.orderStacks(),
                revealed.bases(), revealed.installations(), revealed.transports(), revealed.resourceCards(), revealed.eventCards(),
                revealed.eventDeck(), revealed.guardTokens(), revealed.conquestPointTokens(), revealed.transportImmunity(), revealed.scenarioItems(), revealed.forfeited(), revealed.undoPoints());
        List<Command> offered = Games.ENGINE.legalCommands(pending, turn.current());
        assertFalse(offered.isEmpty());
        assertTrue(CommandKinds.waits(offered), offered::toString);
        assertTrue(CommandKinds.waits(List.of()));
    }
}
