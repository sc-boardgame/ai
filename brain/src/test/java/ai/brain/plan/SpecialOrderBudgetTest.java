package ai.brain.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.PlanetDef;
import engine.command.Command;
import engine.query.RegroupingQuery;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.ModuleType;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.Unit;
import engine.state.UnitId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.pcollections.PMap;

/**
 * The Special Order Pool budget ({@code SPO-BW-035}, {@code SPO-BW-037}), the fix for the
 * expansion that never mobilized (issue ui-browser#69): under Brood War a gold token placed with
 * no pool room can only be traded for an Event card, so the planners must reach for the ordinary
 * token instead.
 */
class SpecialOrderBudgetTest {

    private static Situation situation(Games.Position pos, PlayerId actor, SeatMemory memory) {
        SeatInput in = pos.inputFor(actor);
        return new Situation(DecisionRouter.classify(in.view(), in.legal()), in, memory,
                new Board(in.view(), Games.CATALOG), PolicyProfile.DEFAULT, DecisionRng.of(1, actor, in.seq()));
    }

    private static Games.Position firstPlanning(boolean broodWar) {
        return Games.playUntil(11, broodWar, s -> Games.topIs(s, Frame.PlanningFrame.class));
    }

    private static Command.PlaceOrder aSpecial(Situation s) {
        return s.offered(Command.PlaceOrder.class).stream().filter(Command.PlaceOrder::special).findFirst()
                .orElseThrow(() -> new AssertionError("no special placement offered"));
    }

    /**
     * Under the base game {@code SPO-BG-020} gates the placement itself — the opening round offers
     * no gold token at all — so the budget never has to withhold one and the gold flag stays a plus.
     */
    @Test
    void theBaseGameStillPrefersTheGoldToken() {
        Games.Position pos = firstPlanning(false);
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        assertTrue(s.offered(Command.PlaceOrder.class).stream().noneMatch(Command.PlaceOrder::special),
                "SPO-BG-030: no R&D module yet, so no special order may be placed");
        Command.PlaceOrder ordinary = s.offered(Command.PlaceOrder.class).get(0);
        Command.PlaceOrder gold =
                new Command.PlaceOrder(ordinary.player(), ordinary.type(), ordinary.planet(), true);

        assertTrue(SpecialOrderBudget.executable(s.board(), gold.planet()));
        assertEquals(SpecialOrderBudget.USEFUL,
                SpecialOrderBudget.placementAdjustment(s.board(), s.memory(), gold));
    }

    /** {@code SPO-BW-035}: no R&D module in the opening round means no room. */
    @Test
    void theBroodWarOpeningRoundCannotExecuteAGoldToken() {
        Games.Position pos = firstPlanning(true);
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        Command.PlaceOrder special = aSpecial(s);

        assertEquals(0, s.board().specialOrderPoolRoom());
        assertEquals(0, SpecialOrderBudget.roomLeft(s.board(), s.memory()));
        assertFalse(SpecialOrderBudget.executable(s.board(), special.planet()));
        assertEquals(SpecialOrderBudget.DEAD,
                SpecialOrderBudget.placementAdjustment(s.board(), s.memory(), special));
    }

    /**
     * The regression from issue ui-browser#69: the planner took the gold Build and the gold
     * Mobilize of an expansion in round 1, both of which could only be forfeited, so the units
     * never arrived and no base was founded.
     */
    @Test
    void theHeuristicPlannerRanksTheOrdinaryTokenAboveADeadGoldOne() {
        Games.Position pos = firstPlanning(true);
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
        Map<Command.PlaceOrder, Double> scores = new java.util.HashMap<>();
        new HeuristicOrderPlanner().rank(s, offered).forEach(r -> scores.put(r.command(), r.score()));

        int pairs = 0;
        for (Command.PlaceOrder gold : offered) {
            if (!gold.special()) {
                continue;
            }
            Command.PlaceOrder plain = new Command.PlaceOrder(gold.player(), gold.type(), gold.planet(), false);
            if (!scores.containsKey(plain)) {
                continue;
            }
            pairs++;
            assertTrue(scores.get(plain) > scores.get(gold),
                    () -> "gold " + gold.type() + " on " + gold.planet().name() + " outranks the ordinary token");
        }
        assertTrue(pairs > 0, "no type/planet was offered as both an ordinary and a gold token");
    }

    /** {@code SPO-BW-035}: one R&D module pays for exactly one gold token per round. */
    @Test
    void anRAndDModuleBuysOneGoldTokenAndTheNextIsDead() {
        Games.Position pos = firstPlanning(true);
        PlayerId actor = pos.whoMayAct();
        GameState withModule = withResearchAndDevelopment(pos.state(), actor);
        Situation s = situation(new Games.Position(withModule, pos.memories(), pos.commands()), actor,
                pos.memories().get(actor));
        Command.PlaceOrder special = aSpecial(s);

        assertEquals(1, s.board().specialOrderPoolRoom());
        assertTrue(SpecialOrderBudget.executable(s.board(), special.planet()));
        assertEquals(SpecialOrderBudget.USEFUL,
                SpecialOrderBudget.placementAdjustment(s.board(), s.memory(), special));

        // The first gold token placed this round claims the only slot; the second has nothing left.
        SeatMemory afterOne = s.memory().afterCommand(special);
        assertEquals(0, SpecialOrderBudget.roomLeft(s.board(), afterOne));
        assertEquals(SpecialOrderBudget.DEAD,
                SpecialOrderBudget.placementAdjustment(s.board(), afterOne, special));
    }

    /**
     * {@code SPO-BW-037}: where we control a strategic area our ordinary tokens are already treated
     * as special and a gold one never enters the pool — so spending gold there buys nothing.
     */
    @Test
    void aStrategicAreaMakesTheGoldTokenRedundantRatherThanDead() {
        // The first seeded Brood War galaxy with a free strategic area: which planets a seed deals
        // moves whenever the engine's Setup consumes its Rng differently (BW11's Event deck did).
        Games.Position pos = null;
        GameState holding = null;
        for (long seed = 11; seed < 60 && holding == null; seed++) {
            pos = Games.playUntil(seed, true, st -> Games.topIs(st, Frame.PlanningFrame.class));
            holding = withUnitOnAStrategicArea(pos.state(), pos.whoMayAct()).orElse(null);
        }
        if (holding == null) {
            throw new AssertionError("no seeded galaxy has a free strategic area");
        }
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(new Games.Position(holding, pos.memories(), pos.commands()), actor,
                pos.memories().get(actor));
        Command.PlaceOrder gold = s.offered(Command.PlaceOrder.class).stream()
                .filter(c -> c.special() && s.board().controlsStrategicAreaOn(actor, c.planet()))
                .findFirst().orElseThrow(() -> new AssertionError("no gold placement on the strategic-area planet"));
        assertTrue(SpecialOrderBudget.executable(s.board(), gold.planet()));
        assertEquals(SpecialOrderBudget.REDUNDANT,
                SpecialOrderBudget.placementAdjustment(s.board(), s.memory(), gold));
        // A gold token executed there never reaches the pool, so it does not spend the budget.
        assertEquals(SpecialOrderBudget.roomLeft(s.board(), s.memory()),
                SpecialOrderBudget.roomLeft(s.board(), s.memory().afterCommand(gold)));
    }

    /** A placed gold token is remembered as gold — what {@link SpecialOrderBudget#roomLeft} counts. */
    @Test
    void placedGoldTokensAreRememberedAsGold() {
        Games.Position pos = firstPlanning(true);
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        Command.PlaceOrder special = aSpecial(s);
        List<PlacedOrder> placed = s.memory().afterCommand(special).ownOrders();
        assertTrue(placed.get(placed.size() - 1).special());
    }

    /**
     * The same state with one of {@code seat}'s units moved onto a strategic area
     * ({@code SPO-BW-037}), so he controls it.
     */
    private static java.util.Optional<GameState> withUnitOnAStrategicArea(GameState state, PlayerId seat) {
        for (PlanetDef def : Games.CATALOG.planets().values()) {
            PlanetId planet = new PlanetId(def.id().name());
            if (!state.planets().containsKey(planet) || state.planets().get(planet).inPlayerHand().isPresent()) {
                continue;
            }
            for (int area = 0; area < def.areaCount(); area++) {
                if (!def.areas().get(area).strategic()
                        || RegroupingQuery.hasEnemyUnitInArea(state, seat, planet, area)) {
                    continue;
                }
                for (Unit unit : state.units().values()) {
                    if (!unit.id().owner().equals(seat)) {
                        continue;
                    }
                    Unit moved = new Unit(unit.id(), planet, area);
                    return java.util.Optional.of(withUnits(state, state.units().plus(unit.id(), moved)));
                }
            }
        }
        return java.util.Optional.empty();
    }

    private static GameState withUnits(GameState state, PMap<UnitId, Unit> units) {
        return new GameState(state.flow(), state.rng(), state.ruleset(), state.players(), state.planets(),
                state.routes(), units, state.orders(), state.orderStacks(), state.bases(), state.installations(),
                state.transports(), state.resourceCards(), state.eventCards(), state.eventDeck(), state.guardTokens(), state.conquestPointTokens(), state.transportImmunity(), state.scenarioItems(), state.forfeited(), state.undoPoints());
    }

    /** The same state with one built R&D module for {@code seat} — one Special Order Pool slot. */
    private static GameState withResearchAndDevelopment(GameState state, PlayerId seat) {
        Player p = state.players().get(seat);
        Player withModule = new Player(p.id(), p.faction(), p.conquestPoints(), p.workerPool(), p.buildingLevels(),
                p.moduleCounts().plus(ModuleType.RESEARCH_AND_DEVELOPMENT, 1), p.combatCardDrawPile(), p.hand(),
                p.discardPile(), p.technologyDeck(), p.playAreaTechnologies(), p.eliminated(), p.resourceTokens(),
                p.chosenLeadershipCards(), p.leadershipCardsInPlayArea(), p.specialOrderPool(), p.armedLeadershipCards());
        return new GameState(state.flow(), state.rng(), state.ruleset(), state.players().plus(seat, withModule),
                state.planets(), state.routes(), state.units(), state.orders(), state.orderStacks(), state.bases(),
                state.installations(), state.transports(), state.resourceCards(), state.eventCards(), state.eventDeck(),
                state.guardTokens(), state.conquestPointTokens(), state.transportImmunity(), state.scenarioItems(), state.forfeited(), state.undoPoints());
    }
}
