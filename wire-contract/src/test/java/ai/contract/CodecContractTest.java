package ai.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.wire.WireCodec;
import com.fasterxml.jackson.databind.JsonNode;
import engine.command.Command;
import engine.event.Event;
import engine.state.Frame;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import engine.view.PlayerView;
import engine.view.RedactedEvent;
import java.util.List;
import org.junit.jupiter.api.Test;
import scboardgame.server.codec.CommandCodec;
import scboardgame.server.codec.OutboundJson;

/**
 * docs/implementation-plan.md A1.8: the brain's codec and the server's agree in both directions —
 * what the server sends, the brain decodes to an equal value; what the brain sends, the server
 * decodes to an equal command.
 */
class CodecContractTest {

    @Test
    void serverViewEnvelopesDecodeToEqualViews() {
        for (int stopAt : new int[] {0, 20, 60, 110, 170}) {
            Games.Position pos = Games.playUntil(33, false, s -> false, stopAt);
            for (PlayerId seat : List.of(Games.P1, Games.P2)) {
                PlayerView view = Games.ENGINE.viewFor(pos.state(), seat);
                JsonNode envelope = OutboundJson.viewEnvelope(stopAt, view);
                WireCodec.ViewSnapshot decoded = WireCodec.decodeViewEnvelope(envelope);
                assertEquals(stopAt, decoded.seq());
                assertEquals(view, decoded.view());
            }
        }
    }

    @Test
    void serverBattleViewDecodes() {
        Games.Position pos = Games.playUntil(3, false, s -> Games.topIs(s, Frame.BattleFrame.class), 5000);
        PlayerView view = Games.ENGINE.viewFor(pos.state(), Games.P1);
        assertEquals(view, WireCodec.decodeViewEnvelope(OutboundJson.viewEnvelope(1, view)).view());
    }

    @Test
    void commandsCrossBothCodecs() {
        int checked = 0;
        for (int stopAt : new int[] {0, 8, 40, 80, 130}) {
            Games.Position pos = Games.playUntil(33, false, s -> false, stopAt);
            for (PlayerId seat : List.of(Games.P1, Games.P2)) {
                for (Command c : Games.ENGINE.legalCommands(pos.state(), seat)) {
                    // brain → server
                    assertEquals(c, CommandCodec.decode(WireCodec.encodeCommand(c).toString()));
                    // server → brain (the legal-commands list)
                    assertEquals(c, WireCodec.decodeCommand(CommandCodec.encode(c)));
                    checked++;
                }
            }
        }
        assertTrue(checked > 50);
    }

    @Test
    void serverEventEnvelopesDecode() {
        Games.Position pos = Games.playUntil(33, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        Command c = Games.ENGINE.legalCommands(pos.state(), actor).get(0);
        engine.ReduceResult.Reduced r = (engine.ReduceResult.Reduced) Games.ENGINE.reduce(pos.state(), c);
        long seq = 7;
        for (Event e : r.events()) {
            RedactedEvent redacted = EventRedactor.redact(e, Games.P2);
            WireCodec.EventEnvelope decoded = WireCodec.decodeEventEnvelope(OutboundJson.eventEnvelope(seq, redacted));
            assertEquals(seq, decoded.seq());
            assertEquals(redacted, decoded.event());
            seq++;
        }
    }

    @Test
    void everyCommandKindIsKnownToBothSides() {
        for (Class<?> kind : Command.class.getPermittedSubclasses()) {
            assertTrue(CommandCodec.registeredTypes().contains(kind.getSimpleName()), kind.getSimpleName());
        }
        assertEquals(Command.class.getPermittedSubclasses().length, CommandCodec.registeredTypes().size());
    }
}
