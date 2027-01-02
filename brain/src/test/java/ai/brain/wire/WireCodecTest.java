package ai.brain.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import engine.catalog.UnitDefId;
import engine.command.Command;
import engine.command.EventCardResolution;
import engine.event.Event;
import engine.state.BattleSide;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.TriggeredSplash;
import engine.state.UnitId;
import engine.state.UnitLossCause;
import engine.view.EventRedactor;
import engine.view.PlayerView;
import engine.view.RedactedEvent;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePSet;
import org.pcollections.PSet;
import org.pcollections.TreePVector;

/** The brain's codec round-trips real views, commands and events through its own two directions. */
class WireCodecTest {

    @Test
    void everyOfferedCommandRoundTripsAtSeveralPositions() {
        int checked = 0;
        for (int stopAt : new int[] {0, 5, 12, 30, 60, 90, 120, 150, 180}) {
            Games.Position pos = Games.playUntil(21, false, s -> false, stopAt);
            if (Games.isOver(pos.state())) {
                break;
            }
            for (PlayerId seat : List.of(Games.P1, Games.P2)) {
                for (Command c : Games.ENGINE.legalCommands(pos.state(), seat)) {
                    ObjectNode encoded = WireCodec.encodeCommand(c);
                    assertEquals(c.getClass().getSimpleName(), encoded.get(WireCodec.TYPE_KEY).textValue());
                    Command decoded = WireCodec.decodeCommand(encoded);
                    assertEquals(c, decoded);
                    checked++;
                }
            }
        }
        assertTrue(checked > 50, "checked " + checked);
    }

    @Test
    void viewsRoundTripThroughEncodeAndDecode() {
        for (int stopAt : new int[] {0, 25, 70, 140}) {
            Games.Position pos = Games.playUntil(21, false, s -> false, stopAt);
            for (PlayerId seat : List.of(Games.P1, Games.P2)) {
                PlayerView view = Games.ENGINE.viewFor(pos.state(), seat);
                JsonNode encoded = WireCodec.encode(view);
                PlayerView decoded = (PlayerView) WireCodec.decode(PlayerView.class, encoded);
                assertEquals(view, decoded);
            }
        }
    }

    @Test
    void battleViewRoundTrips() {
        Games.Position pos = Games.playUntil(3, false, s -> Games.topIs(s, Frame.BattleFrame.class), 5000);
        if (Games.topIs(pos.state(), Frame.BattleFrame.class)) {
            PlayerView view = Games.ENGINE.viewFor(pos.state(), Games.P1);
            assertEquals(view, WireCodec.decode(PlayerView.class, WireCodec.encode(view)));
        }
    }

    @Test
    void redactedEventsRoundTrip() {
        Games.Position pos = Games.playUntil(21, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        Command c = Games.ENGINE.legalCommands(pos.state(), actor).get(0);
        engine.ReduceResult.Reduced r = (engine.ReduceResult.Reduced) Games.ENGINE.reduce(pos.state(), c);
        for (Event e : r.events()) {
            RedactedEvent redacted = EventRedactor.redact(e, Games.P2);
            JsonNode encoded = WireCodec.encode(redacted);
            assertEquals(redacted, WireCodec.decode(RedactedEvent.class, encoded));
        }
    }

    @Test
    void strictness() {
        ObjectNode bad = WireCodec.mapper().createObjectNode();
        bad.put(WireCodec.TYPE_KEY, "DeclineEventCards");
        bad.put("player", "player1");
        bad.put("extra", 1);
        assertThrows(WireCodec.WireError.class, () -> WireCodec.decodeCommand(bad));
        ObjectNode unknown = WireCodec.mapper().createObjectNode();
        unknown.put(WireCodec.TYPE_KEY, "NoSuchCommand");
        assertThrows(WireCodec.WireError.class, () -> WireCodec.decodeCommand(unknown));
    }

    @Test
    void anEmptyEventDeckDecodesToANullTopStageButOtherNullsStayRefused() {
        Games.Position pos = Games.playUntil(21, false, s -> false, 0);
        PlayerView view = Games.ENGINE.viewFor(pos.state(), Games.P1);
        ObjectNode emptyDeck = (ObjectNode) WireCodec.encode(view);
        emptyDeck.putNull("eventDeckTopStage");
        PlayerView decoded = (PlayerView) WireCodec.decode(PlayerView.class, emptyDeck);
        assertEquals(null, decoded.eventDeckTopStage());
        ObjectNode nullPlayer = (ObjectNode) WireCodec.encode(view);
        nullPlayer.putNull("player");
        assertThrows(WireCodec.WireError.class, () -> WireCodec.decode(PlayerView.class, nullPlayer));
    }

    /** Bot and server of one game can come from different releases. */
    @Test
    void aViewOfAnOlderOrANewerServerIsStillRead() {
        Games.Position pos = Games.playUntil(21, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerView view = Games.ENGINE.viewFor(pos.state(), Games.P1);
        ObjectNode newer = (ObjectNode) WireCodec.encode(view);
        newer.put("somethingNew", 1);
        ((ObjectNode) newer.get("state")).put("somethingNew", 1);
        assertEquals(view, WireCodec.decode(PlayerView.class, newer));
        ObjectNode older = (ObjectNode) WireCodec.encode(view);
        older.remove(List.of("unusedOrders", "unusedSpecialOrders", "undoableMoves"));
        ((ObjectNode) older.get("state")).remove(List.of("forfeited", "undoPoints"));
        PlayerView decoded = (PlayerView) WireCodec.decode(PlayerView.class, older);
        assertTrue(decoded.unusedOrders().isEmpty() && decoded.unusedSpecialOrders().isEmpty());
        assertEquals(view.state(), decoded.state());
        older.remove("eventDeckSize");
        assertThrows(WireCodec.WireError.class, () -> WireCodec.decode(PlayerView.class, older));
    }

    /** A server on an older engine doesn't say why units were destroyed. */
    @Test
    void aBattleOfAnOlderServerIsStillRead() {
        Games.Position pos = Games.playUntil(21, false, s -> Games.topIs(s, Frame.BattleFrame.class));
        PlayerView view = Games.ENGINE.viewFor(pos.state(), Games.P1);
        ObjectNode older = (ObjectNode) WireCodec.encode(view);
        older.findParents("losses").forEach(frame -> ((ObjectNode) frame).remove("losses"));
        older.findParents("revealedFinalAttack").forEach(skirmish -> ((ObjectNode) skirmish).remove("revealedFinalAttack"));
        older.findParents("eligibleReinforcements").forEach(skirmish -> ((ObjectNode) skirmish).remove("eligibleReinforcements"));
        assertEquals(view, WireCodec.decode(PlayerView.class, older));

        Frame.BattleFrame battle = (Frame.BattleFrame) pos.state().flow().stack().get(0);
        Frame.BattleFrame splash = battle.withTriggeredSplash(TreePVector.singleton(
                new TriggeredSplash.CardTriggered(BattleSide.DEFENDER, new CardId(1), battle.defender(), 0)));
        ObjectNode unowned = (ObjectNode) WireCodec.encode(splash);
        ((ObjectNode) unowned.get("triggeredSplash").get(0)).remove(List.of("owner", "skirmishIndex"));
        assertEquals(splash, WireCodec.decode(Frame.class, unowned));

        UnitId zealot = new UnitId(Games.P1, new UnitDefId("protoss_zealot"), 0);
        RedactedEvent lost = new RedactedEvent.UnitDestroyed(Games.P1, zealot, new UnitLossCause.OverUnitLimit());
        ObjectNode event = (ObjectNode) WireCodec.encode(lost);
        assertEquals(lost, WireCodec.decode(RedactedEvent.class, event));
        event.remove("cause");
        assertEquals(new RedactedEvent.UnitDestroyed(Games.P1, zealot, null), WireCodec.decode(RedactedEvent.class, event));
    }

    /** An order that did nothing draws an Event card, and the view says so beforehand. */
    @Test
    void aBuildOrderOfAServerThatDoesNotCountWorkersIsStillRead() {
        Games.Position pos = Games.playUntil(21, false, s -> Games.topIs(s, Frame.BuildFrame.class));
        PlayerView view = Games.ENGINE.viewFor(pos.state(), Games.P1);
        ObjectNode older = (ObjectNode) WireCodec.encode(view);
        older.remove("endingOrderDrawsEventCard");
        int removed = 0;
        for (JsonNode frame : older.at("/state/flow/stack")) {
            removed += ((ObjectNode) frame).remove("workersAndTransportsBuilt") != null ? 1 : 0;
        }
        assertEquals(1, removed);
        PlayerView decoded = (PlayerView) WireCodec.decode(PlayerView.class, older);
        assertEquals(false, decoded.endingOrderDrawsEventCard());
        assertEquals(view.state(), decoded.state());
    }

    /** A server on an older engine refuses the field, and never offers a gift that would need it. */
    @Test
    void anEventCardGiftThatDestroysNothingIsWrittenAsForAnOlderServer() {
        EventCardId card = Games.CATALOG.eventCards().keySet().iterator().next();
        UnitId zealot = new UnitId(Games.P1, new UnitDefId("protoss_zealot"), 0);
        for (PSet<UnitId> destroyed : List.of(HashTreePSet.<UnitId>empty(), HashTreePSet.singleton(zealot))) {
            Command play = new Command.PlayEventCard(Games.P1, card,
                    new EventCardResolution.GainUnitsChoice(0, new PlanetId("bhekar_ro"), 1, destroyed));
            ObjectNode encoded = WireCodec.encodeCommand(play);
            assertEquals(!destroyed.isEmpty(), encoded.toString().contains("destroyed"));
            assertEquals(play, WireCodec.decodeCommand(encoded));
        }
    }

    @Test
    void idsAreBareScalarsAndCompositeIdsAreObjects() {
        Command c = new Command.DeclineEventCards(new PlayerId("player1"));
        assertEquals("{\"@type\":\"DeclineEventCards\",\"player\":\"player1\"}", WireCodec.encodeCommand(c).toString());
    }
}
