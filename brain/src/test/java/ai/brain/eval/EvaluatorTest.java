package ai.brain.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.Player;
import engine.state.PlayerId;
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
                me.leadershipCardsInPlayArea(), me.specialOrderPool());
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
                me.leadershipCardsInPlayArea(), me.specialOrderPool());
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

    @Test
    void objectiveProgressIsBounded() {
        Board b = boardAtFirstPlanning(3, Games.P1);
        double p = Evaluator.objectiveProgress(b, Games.P1);
        assertTrue(p >= 0 && p <= 1, "progress " + p);
    }

    private static GameState withPlayers(GameState s, org.pcollections.PMap<PlayerId, Player> players) {
        return new GameState(s.flow(), s.rng(), s.ruleset(), players, s.planets(), s.routes(), s.units(), s.orders(),
                s.orderStacks(), s.bases(), s.installations(), s.transports(), s.resourceCards(), s.eventCards(),
                s.eventDeck(), s.guardTokens());
    }
}
