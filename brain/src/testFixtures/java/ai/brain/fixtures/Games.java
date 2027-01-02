package ai.brain.fixtures;

import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.CommandKinds;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.Engine;
import engine.EngineImpl;
import engine.ReduceResult;
import engine.catalog.Catalog;
import engine.catalog.CatalogFixtures;
import engine.command.Command;
import engine.event.Event;
import engine.query.ScenarioQuery;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.ModuleType;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.Ruleset;
import engine.state.Variant;
import engine.view.EventRedactor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.pcollections.HashTreePSet;
import org.pcollections.TreePVector;

/**
 * Test fixture: drives a real game with {@link ReflexBot}s until a predicate on the full state
 * holds, so tests can obtain genuine mid-game views (a Planning phase, an open battle, a Build
 * order) without hand-building state.
 */
public final class Games {

    public static final Catalog CATALOG = CatalogFixtures.m1Stub();
    public static final Engine ENGINE = new EngineImpl(CATALOG);
    public static final PlayerId P1 = new PlayerId("player1");
    public static final PlayerId P2 = new PlayerId("player2");

    /** A game position: full state plus each seat's memory as the bots have accumulated it. */
    public record Position(GameState state, Map<PlayerId, SeatMemory> memories, int commands) {

        public SeatInput inputFor(PlayerId seat) {
            return new SeatInput(ENGINE.viewFor(state, seat), CommandKinds.choices(ENGINE.legalCommands(state, seat)), commands);
        }

        public PlayerId whoMayAct() {
            for (PlayerId p : state.flow().turnOrder()) {
                if (!CommandKinds.waits(ENGINE.legalCommands(state, p))) {
                    return p;
                }
            }
            throw new IllegalStateException("nobody may act");
        }
    }

    private Games() {
    }

    public static GameState newGame(long seed, boolean broodWar) {
        return GameState.newGame(TreePVector.from(List.of(P1, P2)), new Ruleset(broodWar, HashTreePSet.empty()), seed);
    }

    /** A new game with optional rules ({@code VAR-*}), its Setup not yet begun. */
    public static GameState newGame(long seed, boolean broodWar, int players, Variant... options) {
        List<PlayerId> seats = IntStream.rangeClosed(1, players).mapToObj(i -> new PlayerId("player" + i)).toList();
        return GameState.newGame(TreePVector.from(seats), new Ruleset(broodWar, HashTreePSet.from(List.of(options))), seed);
    }

    /** {@code state} with one more module of the type for {@code player}. */
    public static GameState withModule(GameState s, PlayerId player, ModuleType module) {
        Player p = s.players().get(player);
        Player richer = new Player(p.id(), p.faction(), p.conquestPoints(), p.workerPool(), p.buildingLevels(),
                p.moduleCounts().plus(module, p.moduleCounts().getOrDefault(module, 0) + 1), p.combatCardDrawPile(), p.hand(), p.discardPile(),
                p.technologyDeck(), p.playAreaTechnologies(), p.eliminated(), p.resourceTokens(), p.chosenLeadershipCards(),
                p.leadershipCardsInPlayArea(), p.specialOrderPool(), p.armedLeadershipCards(), p.lostComponents());
        return new GameState(s.flow(), s.rng(), s.ruleset(), s.players().plus(player, richer), s.planets(), s.routes(), s.units(), s.orders(),
                s.orderStacks(), s.bases(), s.installations(), s.transports(), s.resourceCards(), s.eventCards(), s.eventDeck(), s.guardTokens(),
                s.conquestPointTokens(), s.transportImmunity(), s.scenarioItems(), s.forfeited(), s.undoPoints());
    }

    /** Called with every decision a bot makes while a game is driven, so a test can assert on it. */
    @FunctionalInterface
    public interface DecisionObserver {
        void observe(GameState state, PlayerId seat, SeatInput input, SeatMemory memory, Decision decision);
    }

    /** Plays with default reflex bots until {@code stop} holds on the full state (checked before each command). */
    public static Position playUntil(long seed, boolean broodWar, Predicate<GameState> stop) {
        return playUntil(seed, broodWar, stop, Integer.MAX_VALUE);
    }

    /** As above, but also stops once {@code maxCommands} commands have been applied. */
    public static Position playUntil(long seed, boolean broodWar, Predicate<GameState> stop, int maxCommands) {
        return playUntil(seed, broodWar, stop, maxCommands, (state, seat, input, memory, decision) -> {
        });
    }

    /** As above, showing {@code observer} every decision as it is made. */
    public static Position playUntil(long seed, boolean broodWar, Predicate<GameState> stop, int maxCommands,
                                     DecisionObserver observer) {
        return playUntil(newGame(seed, broodWar), seed, stop, maxCommands, observer);
    }

    /** As above, from a game of the caller's making. */
    public static Position playUntil(GameState start, long seed, Predicate<GameState> stop, int maxCommands,
                                     DecisionObserver observer) {
        GameState state = start;
        List<PlayerId> seats = new ArrayList<>(start.flow().turnOrder());
        if (ScenarioQuery.isTrumpCard(start)) {
            seats.add(ScenarioQuery.UNPLAYED_OVERMIND);
        }
        Map<PlayerId, Bot> bots = new HashMap<>();
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        for (PlayerId p : seats) {
            bots.put(p, new ReflexBot(p, CATALOG, PolicyProfile.DEFAULT, seed));
            memories.put(p, SeatMemory.fresh(p));
        }
        int commands = 0;
        while (commands < 20_000) {
            if (stop.test(state) || isOver(state) || commands >= maxCommands) {
                return new Position(state, Map.copyOf(memories), commands);
            }
            boolean acted = false;
            for (PlayerId p : seats) {
                List<Command> legal = CommandKinds.choices(ENGINE.legalCommands(state, p));
                if (CommandKinds.waits(legal)) {
                    continue;
                }
                SeatInput input = new SeatInput(ENGINE.viewFor(state, p), legal, commands);
                Decision d = bots.get(p).decide(input, memories.get(p));
                observer.observe(state, p, input, memories.get(p), d);
                ReduceResult r = ENGINE.reduce(state, d.command());
                if (!(r instanceof ReduceResult.Reduced red)) {
                    throw new IllegalStateException("refused " + d.command() + ": " + r);
                }
                state = red.state();
                memories.put(p, memories.get(p).afterDecision(d));
                for (Event e : red.events()) {
                    for (PlayerId q : seats) {
                        memories.put(q, memories.get(q).afterEvent(EventRedactor.redact(e, q)));
                    }
                }
                commands++;
                acted = true;
                break;
            }
            if (!acted) {
                throw new IllegalStateException("stalled at " + state.flow().stack().get(0));
            }
        }
        throw new IllegalStateException("step cap reached");
    }

    public static boolean isOver(GameState state) {
        return !state.flow().stack().isEmpty() && state.flow().stack().get(0) instanceof Frame.GameOverFrame;
    }

    public static boolean topIs(GameState state, Class<? extends Frame> frame) {
        return !state.flow().stack().isEmpty() && frame.isInstance(state.flow().stack().get(0));
    }
}
