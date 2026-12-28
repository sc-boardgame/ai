package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.router.Cluster;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.state.GameState;
import engine.state.ModuleType;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Reveal order in the Execution phase ({@code EXEC-BG-030}): a gold token the Special Order Pool
 * has no room for can only be traded for an Event card ({@code SPO-BW-035}, {@code EXEC-BG-050}),
 * so the orders that still do something go first (issue ui-browser#69).
 */
class ExecutionPolicyRevealTest {

    /** A Brood War position where our seat has two of its own orders to reveal. */
    private record Reveal(Games.Position pos, PlayerId actor, List<Command.RevealOrder> offered) {
    }

    private static Reveal twoRevealsAvailable() {
        Games.Position pos = Games.playUntil(11, true, s -> {
            for (PlayerId p : s.flow().turnOrder()) {
                long reveals = Games.ENGINE.legalCommands(s, p).stream()
                        .filter(Command.RevealOrder.class::isInstance).count();
                if (reveals >= 2) {
                    return true;
                }
            }
            return false;
        });
        for (PlayerId p : pos.state().flow().turnOrder()) {
            List<Command.RevealOrder> offered = Games.ENGINE.legalCommands(pos.state(), p).stream()
                    .filter(Command.RevealOrder.class::isInstance).map(Command.RevealOrder.class::cast).toList();
            if (offered.size() >= 2) {
                return new Reveal(pos, p, offered);
            }
        }
        throw new AssertionError("no seat with two reveals");
    }

    /** Our own memory of the round: a gold order on {@code gold}, an ordinary one on {@code plain}. */
    private static SeatMemory memory(PlayerId seat, PlanetId gold, PlanetId plain) {
        return SeatMemory.fresh(seat)
                .afterCommand(new Command.PlaceOrder(seat, OrderType.MOBILIZE, gold, true))
                .afterCommand(new Command.PlaceOrder(seat, OrderType.MOBILIZE, plain, false));
    }

    private static Situation situation(GameState state, Games.Position pos, PlayerId actor, SeatMemory memory) {
        Games.Position at = new Games.Position(state, pos.memories(), pos.commands());
        SeatInput in = at.inputFor(actor);
        return new Situation(ai.brain.router.DecisionRouter.classify(in.view(), in.legal()), in, memory,
                new Board(in.view(), Games.CATALOG), PolicyProfile.DEFAULT, DecisionRng.of(1, actor, in.seq()));
    }

    private static double scoreOf(Decision d, PlanetId planet) {
        for (Candidate c : d.candidates()) {
            if (c.command() instanceof Command.RevealOrder r && r.planet().equals(planet)) {
                return c.score();
            }
        }
        throw new AssertionError("no candidate for " + planet.name());
    }

    @Test
    void aGoldTokenWithNoPoolRoomIsRevealedLast() {
        Reveal r = twoRevealsAvailable();
        PlanetId gold = r.offered().get(0).planet();
        PlanetId plain = r.offered().get(1).planet();
        Situation s = situation(r.pos().state(), r.pos(), r.actor(), memory(r.actor(), gold, plain));
        assertEquals(Cluster.EXECUTION_REVEAL, s.cluster());
        assertEquals(0, s.board().specialOrderPoolRoom());

        Decision d = new ExecutionPolicy().decide(s).orElseThrow();
        assertTrue(scoreOf(d, gold) <= 0.5, "the unexecutable gold token must sink to the bottom");
        assertTrue(scoreOf(d, gold) < scoreOf(d, plain), "the ordinary order is revealed first");
    }

    @Test
    void aGoldTokenThePoolHasRoomForIsRevealedOnItsMerits() {
        Reveal r = twoRevealsAvailable();
        PlanetId gold = r.offered().get(0).planet();
        PlanetId plain = r.offered().get(1).planet();
        SeatMemory memory = memory(r.actor(), gold, plain);
        Situation withRoom = situation(withResearchAndDevelopment(r.pos().state(), r.actor()), r.pos(), r.actor(), memory);
        assertEquals(1, withRoom.board().specialOrderPoolRoom());

        double unbudgeted = ExecutionPolicy.revealValue(withRoom.board(), gold, OrderType.MOBILIZE);
        assertEquals(unbudgeted, scoreOf(new ExecutionPolicy().decide(withRoom).orElseThrow(), gold));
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
