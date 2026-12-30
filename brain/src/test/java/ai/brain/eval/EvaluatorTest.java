package ai.brain.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.state.Base;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.ResourceCard;
import engine.state.ResourceCardId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import org.junit.jupiter.api.Test;

/** docs/architecture.md §5.7: the score moves the way the rules say it should. */
class EvaluatorTest {

    private static Board boardAtFirstPlanning(long seed, PlayerId viewer) {
        Games.Position pos = Games.playUntil(seed, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        return new Board(Games.ENGINE.viewFor(pos.state(), viewer), Games.CATALOG);
    }

    @Test
    void moreConquestPointsScoreHigher() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        Evaluator e = new Evaluator();
        double before = e.score(b, Games.P1).total();
        GameState s = b.state();
        Player me = s.players().get(Games.P1);
        Player richer = new Player(me.id(), me.faction(), me.conquestPoints() + 5, me.workerPool(), me.buildingLevels(),
                me.moduleCounts(), me.combatCardDrawPile(), me.hand(), me.discardPile(), me.technologyDeck(),
                me.playAreaTechnologies(), me.eliminated(), me.resourceTokens(), me.chosenLeadershipCards(),
                me.leadershipCardsInPlayArea(), me.specialOrderPool(), me.armedLeadershipCards());
        GameState next = withPlayers(s, s.players().plus(Games.P1, richer));
        Board b2 = new Board(Games.ENGINE.viewFor(next, Games.P1), Games.CATALOG);
        double after = e.score(b2, Games.P1).total();
        assertTrue(after > before, "cp " + before + " -> " + after);
        assertTrue(e.score(b2, Games.P1).terms().get("conquestPoints") > 0);
    }

    @Test
    void anEliminatedPlayerScoresLowest() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        GameState s = b.state();
        Player me = s.players().get(Games.P1);
        Player gone = new Player(me.id(), me.faction(), me.conquestPoints(), me.workerPool(), me.buildingLevels(),
                me.moduleCounts(), me.combatCardDrawPile(), me.hand(), me.discardPile(), me.technologyDeck(),
                me.playAreaTechnologies(), true, me.resourceTokens(), me.chosenLeadershipCards(),
                me.leadershipCardsInPlayArea(), me.specialOrderPool(), me.armedLeadershipCards());
        GameState next = withPlayers(s, s.players().plus(Games.P1, gone));
        Board b2 = new Board(Games.ENGINE.viewFor(next, Games.P1), Games.CATALOG);
        assertTrue(new Evaluator().score(b2, Games.P1).total() < -500);
    }

    @Test
    void startingPositionHasNoThreatOnHomePlanetWithoutEnemyTransports() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        ThreatMap t = ThreatMap.forPlayer(b, Games.P1);
        var home = b.basesOf(Games.P1).get(0).planet();
        // Two-player setup: each player's base planet is placed by that player, and the opponent's
        // single transport sits on a route by their own base planet, so unless the galaxy put the
        // planets adjacent and the transport on the connecting route, the threat is zero.
        boolean enemyTransportTouchesHome = b.state().transports().values().stream()
                .filter(tr -> !tr.id().owner().equals(Games.P1))
                .anyMatch(tr -> b.routePlanets(tr.route()).contains(home));
        if (!enemyTransportTouchesHome) {
            assertEquals(0, t.at(home).units());
        }
        assertTrue(t.at(home).strength() >= 0);
    }

    /**
     * The blind spot behind ui-browser#71: units landing on an expansion's empty resource areas
     * changed nothing in the score until the base and the cards arrived, so at a Mobilize order's
     * own horizon the stance search saw only the garrison they left behind. A controlled area
     * ({@code CORE-BG-030}) whose card the seat does not hold is worth its capacity now.
     */
    @Test
    void aUnitStandingOnAnUnclaimedResourceAreaCountsItsCapacity() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        Evaluator e = new Evaluator();
        double before = e.score(b, Games.P1).terms().get("territory");
        GameState s = b.state();
        Base home = b.basesOf(Games.P1).get(0);
        Unit mover = b.unitsOf(Games.P1, home.planet(), home.areaIndex()).get(0);
        // An empty area with a resource card nobody holds, anywhere on the table.
        PlanetId target = null;
        int targetArea = -1;
        for (PlanetId planet : b.placedPlanets()) {
            for (int a = 0; a < b.areaCount(planet) && target == null; a++) {
                ResourceCard card = s.resourceCards().get(new ResourceCardId.AreaResourceCardId(planet, a));
                if (b.isEmpty(planet, a) && (card == null || card.owner().isEmpty()) && b.resourceOf(planet, a).isPresent()) {
                    target = planet;
                    targetArea = a;
                }
            }
        }
        assertNotNull(target, "no empty unclaimed resource area on the table");
        int capacity = b.resourceOf(target, targetArea).orElseThrow().capacity();
        Unit landed = new Unit(mover.id(), new UnitLocation.InArea(target, targetArea));
        GameState next = withUnits(s, s.units().plus(mover.id(), landed));
        Board b2 = new Board(Games.ENGINE.viewFor(next, Games.P1), Games.CATALOG);
        double after = e.score(b2, Games.P1).terms().get("territory");
        assertEquals(Weights.DEFAULT.territory() * capacity, after - before, 1e-9,
                "territory " + before + " -> " + after + " for a " + capacity + "-capacity area");
    }

    /**
     * A base on a poor planet shared with an enemy outweighed a conquest area, so the seat founded one
     * there and left the points to its opponent. Taking a point area from him now beats any base.
     */
    @Test
    void aConquestAreaIsWorthMoreThanABase() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        GameState s = b.state();
        Evaluator e = new Evaluator();
        double before = e.score(b, Games.P1).total();
        PlanetId planet = null;
        int area = -1;
        for (PlanetId p : b.placedPlanets()) {
            for (int a = 0; a < b.areaCount(p); a++) {
                if (b.area(p, a).conquestPoints() > 0 && b.isEmpty(p, a)) {
                    planet = p;
                    area = a;
                }
            }
        }
        assertNotNull(planet, "no empty conquest area on the table");
        Unit mover = b.unitsOf(Games.P1, b.basesOf(Games.P1).get(0).planet()).get(0);
        GameState next = withUnits(s, s.units().plus(mover.id(), new Unit(mover.id(), new UnitLocation.InArea(planet, area))));
        double after = e.score(new Board(Games.ENGINE.viewFor(next, Games.P1), Games.CATALOG), Games.P1).total();
        assertTrue(after - before > Weights.DEFAULT.bases(), before + " -> " + after);
    }

    /** WIN-BG-020: the closer we are to the threshold than he is, the better, and the other way round for him. */
    @Test
    void theRaceIsTheSameFromBothSides() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        double ours = Evaluator.race(b, Games.P1);
        assertTrue(ours > -1 && ours < 1, "race " + ours);
        assertEquals(-ours, Evaluator.race(b, Games.P2), 1e-9);
    }

    /** The first base is what keeps a player going; any other is worth what its planet brings in. */
    @Test
    void theOnlyBaseCountsInFull() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        assertEquals(java.util.List.of(1.0), java.util.List.copyOf(Evaluator.baseWorth(b, Games.P1).values()));
    }

    @Test
    void objectiveProgressIsBounded() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        double p = Evaluator.objectiveProgress(b, Games.P1);
        assertTrue(p >= 0 && p <= 1, "progress " + p);
    }

    private static GameState withUnits(GameState s, org.pcollections.PMap<UnitId, Unit> units) {
        return new GameState(s.flow(), s.rng(), s.ruleset(), s.players(), s.planets(), s.routes(), units, s.orders(),
                s.orderStacks(), s.bases(), s.installations(), s.transports(), s.resourceCards(), s.eventCards(),
                s.eventDeck(), s.guardTokens(), s.conquestPointTokens(), s.transportImmunity(), s.scenarioItems(), s.forfeited(), s.undoPoints());
    }

    private static GameState withPlayers(GameState s, org.pcollections.PMap<PlayerId, Player> players) {
        return new GameState(s.flow(), s.rng(), s.ruleset(), players, s.planets(), s.routes(), s.units(), s.orders(),
                s.orderStacks(), s.bases(), s.installations(), s.transports(), s.resourceCards(), s.eventCards(),
                s.eventDeck(), s.guardTokens(), s.conquestPointTokens(), s.transportImmunity(), s.scenarioItems(), s.forfeited(), s.undoPoints());
    }
}
