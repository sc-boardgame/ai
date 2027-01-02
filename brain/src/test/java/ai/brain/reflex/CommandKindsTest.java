package ai.brain.reflex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import engine.catalog.UnitDefId;
import engine.command.Command;
import engine.command.EventCardResolution;
import engine.state.EventCardId;
import engine.state.Flow;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.LeadershipCardId;
import engine.state.OrderId;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.UnitId;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePSet;
import org.pcollections.PSet;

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
        assertEquals(List.of(), Games.ENGINE.legalCommands(pending, turn.current()));
        assertTrue(CommandKinds.waits(List.of()));
        // An Event card for that order is offered all the same; it can wait until the order can be executed.
        EventCardId card = Games.CATALOG.eventCards().keySet().iterator().next();
        assertTrue(CommandKinds.waits(List.of(new Command.UseDoubleTime(turn.current(), turn.revealed().orElseThrow(), card))));
    }

    private static final UnitId ZEALOT = new UnitId(Games.P1, new UnitDefId("protoss_zealot"), 0);
    private static final PlanetId BHEKAR_RO = new PlanetId("bhekar_ro");

    /** An AI tore down its own units for nothing once. */
    @Test
    void ownUnitsAreNotDestroyedForNothing() {
        Command pass = new Command.PassMobilizeStep(Games.P1, new OrderId(Games.P1, OrderType.MOBILIZE, false, 0));
        assertEquals(List.of(pass), CommandKinds.choices(List.of(new Command.DestroyUnit(Games.P1, ZEALOT), pass)));
    }

    @Test
    void aHeroOnlyReplacesAUnitWhereThereIsNoOtherWay() {
        LeadershipCardId hero = Games.CATALOG.leadershipCards().keySet().iterator().next();
        Command replacing = new Command.PlaceHero(Games.P1, hero, BHEKAR_RO, 0, Optional.of(ZEALOT));
        Command free = new Command.PlaceHero(Games.P1, hero, BHEKAR_RO, 1, Optional.empty());
        assertEquals(List.of(free), CommandKinds.choices(List.of(replacing, free)));
        assertEquals(List.of(replacing), CommandKinds.choices(List.of(replacing)));
    }

    @Test
    void eventCardUnitsOnlyReplaceUnitsWhereThereIsNoOtherWay() {
        Iterator<EventCardId> cards = Games.CATALOG.eventCards().keySet().iterator();
        EventCardId card = cards.next();
        EventCardId other = cards.next();
        Command replacing = gift(card, 0, HashTreePSet.singleton(ZEALOT));
        Command free = gift(card, 1, HashTreePSet.empty());
        Command otherCard = gift(other, 0, HashTreePSet.singleton(ZEALOT));
        assertEquals(List.of(free, otherCard), CommandKinds.choices(List.of(replacing, free, otherCard)));
    }

    private static Command gift(EventCardId card, int area, PSet<UnitId> destroyed) {
        return new Command.PlayEventCard(Games.P1, card, new EventCardResolution.GainUnitsChoice(0, BHEKAR_RO, area, destroyed));
    }
}
