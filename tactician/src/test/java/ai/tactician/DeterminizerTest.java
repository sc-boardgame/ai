package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Edits;
import ai.brain.fixtures.Games;
import engine.ReduceResult;
import engine.command.Command;
import engine.state.BattleSide;
import engine.state.BattleStep;
import engine.state.CardId;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.Skirmish;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import engine.state.Variant;
import engine.view.PlayerView;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * docs/implementation-plan.md A3.1: a sample is a full state that the engine accepts, and
 * redacting it for the viewer gives the view back — nothing the seat can see was changed, and
 * nothing it cannot see is missing.
 */
class DeterminizerTest {

    private static void check(Games.Position pos, PlayerId viewer, long seed) {
        PlayerView view = Games.ENGINE.viewFor(pos.state(), viewer);
        GameState sample = Determinizer.sample(view, Games.CATALOG, pos.memories().get(viewer), seed);
        PlayerView again = Games.ENGINE.viewFor(sample, viewer);
        assertEquals(view.orderStacks(), again.orderStacks());
        assertEquals(view.handSizes(), again.handSizes());
        assertEquals(view.combatCardDrawPileSizes(), again.combatCardDrawPileSizes());
        assertEquals(view.drawnEventCardCounts(), again.drawnEventCardCounts());
        assertEquals(view.eventDeckSize(), again.eventDeckSize());
        assertEquals(view.state(), again.state());
        // The sample offers the viewer exactly what the true state offers.
        List<Command> offered = Games.ENGINE.legalCommands(pos.state(), viewer);
        List<Command> fromSample = Games.ENGINE.legalCommands(sample, viewer);
        assertEquals(offered, fromSample);
        // And every seat can act on it without the engine throwing.
        for (PlayerId p : List.of(Games.P1, Games.P2)) {
            Games.ENGINE.legalCommands(sample, p);
        }
    }

    @Test
    void planningPositionsRoundTrip() {
        for (long seed : new long[] {1, 2, 3}) {
            Games.Position pos = Games.playUntil(seed, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
            check(pos, Games.P1, seed);
            check(pos, Games.P2, seed);
        }
    }

    @Test
    void positionsWithOptionalRulesRoundTrip() {
        for (Variant option : List.of(Variant.SURVIVAL, Variant.DISPOSABLE_SPECIAL_ORDERS, Variant.NO_LEADERSHIP_CARDS,
                Variant.LARGER_GALAXY, Variant.MORE_STARTING_PLANET_TOKENS)) {
            Games.Position pos = Games.playUntil(Games.newGame(4, true, 2, option), 4,
                    s -> Games.topIs(s, Frame.BattleFrame.class), Integer.MAX_VALUE, (state, seat, input, memory, decision) -> {
                    });
            check(pos, Games.P1, 7);
            check(pos, Games.P2, 8);
        }
    }

    @Test
    void midPlanningWithFaceDownOrdersRoundTrips() {
        Games.Position pos = Games.playUntil(5, false, s -> s.flow().stack().get(0) instanceof Frame.PlanningFrame f
                && !s.orders().isEmpty() && s.orders().size() >= 3);
        assertTrue(pos.state().orders().size() >= 3);
        check(pos, Games.P1, 7);
        check(pos, Games.P2, 8);
    }

    @Test
    void executionAndBuildPositionsRoundTrip() {
        Games.Position exec = Games.playUntil(5, false, s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f
                && f.revealed().isPresent());
        check(exec, Games.P1, 9);
        check(exec, Games.P2, 10);
        Games.Position build = Games.playUntil(5, false, s -> Games.topIs(s, Frame.BuildFrame.class));
        check(build, Games.P1, 11);
        check(build, Games.P2, 12);
    }

    @Test
    void battlePositionsRoundTrip() {
        Games.Position battle = Games.playUntil(3, false, s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f
                && f.step() == engine.state.BattleStep.PLACE_COMBAT_CARDS, 6000);
        if (Games.topIs(battle.state(), Frame.BattleFrame.class)) {
            check(battle, Games.P1, 13);
            check(battle, Games.P2, 14);
        }
    }

    @Test
    void regroupingPositionsRoundTrip() {
        Games.Position regroup = Games.playUntil(5, false, s -> Games.topIs(s, Frame.RegroupingFrame.class));
        check(regroup, Games.P1, 15);
        check(regroup, Games.P2, 16);
    }

    @Test
    void broodWarSetupRoundTrips() {
        Games.Position pos = Games.playUntil(2, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
        check(pos, Games.P1, 17);
        check(pos, Games.P2, 18);
    }

    @Test
    void ownDeckDrawnStandardIsFilledSoTheSampleOffersTheSameCommands() {
        // A battle in which some side played a standard from the deck (BTL-BG-080): the view hides
        // that card even from its owner, and the sample must still not offer a second standard.
        for (long seed : new long[] {3, 5, 8, 13, 21}) {
            Games.Position pos = Games.playUntil(seed, false, s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f
                    && f.skirmishes().stream().anyMatch(sk -> !sk.cardsRevealed()
                            && (sk.attackerCards().standardFromDeck() || sk.defenderCards().standardFromDeck())), 8000);
            if (!(pos.state().flow().stack().get(0) instanceof Frame.BattleFrame)) {
                continue;
            }
            check(pos, Games.P1, seed);
            check(pos, Games.P2, seed);
        }
    }

    /** {@code KEY-BW-260}: a mind-controlled unit's card comes from the deck of the player it was taken from. */
    @Test
    void aMindControlledUnitsCardIsOneOfItsOriginalOwners() {
        Games.Position pos = Games.playUntil(1, true, s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f
                && f.step() == BattleStep.PLACE_COMBAT_CARDS && f.awaiting().equals(Optional.of(BattleSide.ATTACKER)), 20000);
        Frame.BattleFrame battle = (Frame.BattleFrame) pos.state().flow().stack().get(0);
        PlayerId me = battle.attacker();
        Skirmish first = battle.skirmishes().get(0);
        UnitId stolen = new UnitId(battle.defender(), first.defenderUnit().type(), 90);
        pos = Edits.withUnit(pos, new Unit(stolen, new UnitLocation.InArea(battle.planet(), battle.areaIndex()), Optional.of(me)));
        Frame changed = battle.withSkirmishes(battle.skirmishes().with(0,
                new Skirmish(stolen, first.defenderUnit(), first.supportingUnits())));
        pos = Edits.withTopFrame(pos, changed);

        List<Command> offered = Games.ENGINE.legalCommands(pos.state(), me);
        assertTrue(offered.stream().noneMatch(c -> c instanceof Command.PlaceStandardCard p && p.skirmishIndex() == 0));
        Command fromDeck = offered.stream().filter(c -> c instanceof Command.PlaceCombatCardFromDeck p && p.skirmishIndex() == 0)
                .findFirst().orElseThrow();
        GameState placed = ((ReduceResult.Reduced) Games.ENGINE.reduce(pos.state(), fromDeck)).state();
        Games.Position after = new Games.Position(placed, pos.memories(), pos.commands() + 1);
        check(after, me, 1);
        check(after, battle.defender(), 2);
        GameState sample = Determinizer.sample(Games.ENGINE.viewFor(placed, me), Games.CATALOG, after.memories().get(me), 3);
        CardId card = ((Frame.BattleFrame) sample.flow().stack().get(0)).skirmishes().get(0).attackerCards().standard().orElseThrow();
        assertTrue(Games.CATALOG.factionCardPool().get(placed.players().get(battle.defender()).faction()).contains(card));
    }
}
