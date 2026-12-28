package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import engine.catalog.ResourceType;
import engine.command.Command;
import engine.state.GameState;
import engine.state.OrderType;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.WorkerPool;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePMap;

/**
 * The Event-card option ({@code EXEC-BG-050}) is taken for a Build that can pay for nothing. A
 * worker on a Resource card is the usual way to pay ({@code RES-BG-050}); under Brood War a
 * resource token pays in a worker's place ({@code RES-BW-105}), so a seat out of workers but
 * holding tokens still has a Build worth executing.
 */
class ExecutionPolicyForfeitTest {

    private record At(Games.Position pos, PlayerId actor) {
    }

    /** A Brood War position where a seat has just revealed a Build order and may execute it or take the card. */
    private static At buildRevealed() {
        Games.Position pos = Games.playUntil(11, true, s -> {
            for (PlayerId p : s.flow().turnOrder()) {
                var legal = Games.ENGINE.legalCommands(s, p);
                if (legal.stream().anyMatch(c -> c instanceof Command.ExecuteOrder e && e.order().type() == OrderType.BUILD)
                        && legal.stream().anyMatch(c -> c instanceof Command.TakeEventCardOption)) {
                    return true;
                }
            }
            return false;
        });
        for (PlayerId p : pos.state().flow().turnOrder()) {
            if (Games.ENGINE.legalCommands(pos.state(), p).stream().anyMatch(c -> c instanceof Command.ExecuteOrder)) {
                return new At(pos, p);
            }
        }
        throw new AssertionError("no revealed Build");
    }

    private static GameState withNoWorkersAnd(GameState state, PlayerId seat, int mineralTokens) {
        Player p = state.players().get(seat);
        WorkerPool pool = new WorkerPool(0, p.workerPool().available() + p.workerPool().unavailable(), p.workerPool().working());
        Player edited = new Player(p.id(), p.faction(), p.conquestPoints(), pool, p.buildingLevels(),
                p.moduleCounts(), p.combatCardDrawPile(), p.hand(), p.discardPile(), p.technologyDeck(),
                p.playAreaTechnologies(), p.eliminated(),
                mineralTokens == 0 ? HashTreePMap.empty() : HashTreePMap.singleton(ResourceType.MINERAL, mineralTokens),
                p.chosenLeadershipCards(), p.leadershipCardsInPlayArea(), p.specialOrderPool(), p.armedLeadershipCards());
        return new GameState(state.flow(), state.rng(), state.ruleset(), state.players().plus(seat, edited),
                state.planets(), state.routes(), state.units(), state.orders(), state.orderStacks(), state.bases(),
                state.installations(), state.transports(), state.resourceCards(), state.eventCards(), state.eventDeck(),
                state.guardTokens(), state.conquestPointTokens(), state.transportImmunity(), state.scenarioItems(), state.forfeited(), state.undoPoints());
    }

    private static Decision decide(At at, GameState state) {
        Games.Position edited = new Games.Position(state, at.pos().memories(), at.pos().commands());
        SeatInput in = edited.inputFor(at.actor());
        Situation s = new Situation(DecisionRouter.classify(in.view(), in.legal()), in, at.pos().memories().get(at.actor()),
                new Board(in.view(), Games.CATALOG), PolicyProfile.DEFAULT, DecisionRng.of(1, at.actor(), in.seq()));
        assertTrue(s.cluster() == Cluster.EXECUTION_EXECUTE_OR_EVENT, s.cluster().toString());
        return new ExecutionPolicy().decide(s).orElseThrow();
    }

    private static double best(Decision d, Class<? extends Command> kind) {
        double best = Double.NEGATIVE_INFINITY;
        for (Candidate c : d.candidates()) {
            if (kind.isInstance(c.command())) {
                best = Math.max(best, c.score());
            }
        }
        return best;
    }

    @Test
    void aBuildWithNothingToPayWithIsTradedForTheCard() {
        At at = buildRevealed();
        Decision d = decide(at, withNoWorkersAnd(at.pos().state(), at.actor(), 0));
        assertTrue(best(d, Command.TakeEventCardOption.class) > best(d, Command.ExecuteOrder.class), d.candidates().toString());
    }

    @Test
    void aBuildAResourceTokenCanPayForIsExecuted() {
        At at = buildRevealed();
        Decision d = decide(at, withNoWorkersAnd(at.pos().state(), at.actor(), 1));
        assertTrue(best(d, Command.ExecuteOrder.class) > best(d, Command.TakeEventCardOption.class), d.candidates().toString());
    }
}
