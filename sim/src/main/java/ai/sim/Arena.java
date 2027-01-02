package ai.sim;

import ai.brain.journal.DecisionRecord;
import ai.brain.journal.InMemoryJournal;
import ai.brain.reflex.CommandKinds;
import ai.brain.seat.Bot;
import ai.brain.seat.Candidate;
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
import engine.state.PlayerId;
import engine.state.Ruleset;
import engine.state.Variant;
import engine.view.EventRedactor;
import engine.view.PlayerView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.pcollections.TreePVector;

/**
 * Bot vs. bot in process, no server (docs/architecture.md D7): the engine is driven directly,
 * each seat sees only its redacted {@link PlayerView} and the commands offered to it, and every
 * accepted command's events are redacted per seat and fed to that seat's memory — exactly the
 * information flow a real seat has over HTTP. A refused command is a bot failure and is recorded;
 * a state in which no seat has a legal command while the game is not over is an engine stall.
 */
public final class Arena {

    /** A bot per seat, built once the game's seed is known. */
    public interface BotFactory {
        Bot create(PlayerId seat, Catalog catalog, long seed);

        String name();
    }

    public record Config(List<PlayerId> seats, Ruleset ruleset, long seed, int stepCap) {
        public static Config twoPlayer(long seed, boolean broodWar) {
            return new Config(List.of(new PlayerId("player1"), new PlayerId("player2")),
                    new Ruleset(broodWar, org.pcollections.HashTreePSet.empty()), seed, 20_000);
        }

        public static Config of(int players, long seed, boolean broodWar) {
            List<PlayerId> seats = new ArrayList<>();
            for (int i = 1; i <= players; i++) {
                seats.add(new PlayerId("player" + i));
            }
            return new Config(seats, new Ruleset(broodWar, org.pcollections.HashTreePSet.empty()), seed, 20_000);
        }

        /** Every seat and, in Trump Card, the Overmind nobody plays after them: a bot of his own decides for him. */
        List<PlayerId> actors() {
            List<PlayerId> out = new ArrayList<>(seats);
            if (ruleset.variants().contains(Variant.TRUMP_CARD)) {
                out.add(ScenarioQuery.UNPLAYED_OVERMIND);
            }
            return out;
        }

        /** The same game with optional rules switched on ({@code VAR-*}). */
        public Config with(Variant... variants) {
            return new Config(seats, new Ruleset(ruleset.broodWar(), org.pcollections.HashTreePSet.from(List.of(variants))),
                    seed, stepCap);
        }
    }

    private final Catalog catalog;
    private final Engine engine;

    public Arena() {
        this(CatalogFixtures.m1Stub());
    }

    public Arena(Catalog catalog) {
        this.catalog = catalog;
        this.engine = new EngineImpl(catalog);
    }

    public Catalog catalog() {
        return catalog;
    }

    public Engine engine() {
        return engine;
    }

    /** Plays one game with the same factory for every seat. */
    public GameRecord play(Config config, BotFactory factory) {
        return play(config, seat -> factory);
    }

    /** A look at the full state each time a Planning phase begins (round {@code round}). */
    public interface RoundListener {
        void onRound(int round, GameState state);
    }

    /** A look at every accepted command with the full state it was applied to — for learners. */
    public interface DecisionListener {
        void onCommand(PlayerId seat, GameState before, Command command);
    }

    /**
     * A look at every decision as it is made, with the full state it was made in, what the seat
     * saw, what it remembered and what it answered — the post-mortem's input
     * ({@code ai.sim.postmortem}). Called before the command is applied.
     */
    public interface DecisionSink {
        void onDecision(PlayerId seat, GameState before, SeatInput input, SeatMemory memory, Decision decision);

        DecisionSink NONE = (seat, before, input, memory, decision) -> { };
    }

    /** Plays one game; {@code factories} chooses a factory per seat. */
    public GameRecord play(Config config, Function<PlayerId, BotFactory> factories) {
        return play(config, factories, (round, state) -> { });
    }

    public GameRecord play(Config config, Function<PlayerId, BotFactory> factories, RoundListener listener) {
        return play(config, factories, listener, (seat, before, command) -> { });
    }

    public GameRecord play(Config config, Function<PlayerId, BotFactory> factories, RoundListener listener,
                           DecisionListener decisions) {
        return play(config, factories, listener, decisions, DecisionSink.NONE);
    }

    public GameRecord play(Config config, Function<PlayerId, BotFactory> factories, RoundListener listener,
                           DecisionListener decisions, DecisionSink sink) {
        long t0 = System.nanoTime();
        GameState state = GameState.newGame(TreePVector.from(config.seats()), config.ruleset(), config.seed());
        Map<PlayerId, Bot> bots = new LinkedHashMap<>();
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        Map<PlayerId, String> names = new LinkedHashMap<>();
        for (PlayerId seat : config.actors()) {
            BotFactory f = factories.apply(seat);
            bots.put(seat, f.create(seat, catalog, config.seed()));
            memories.put(seat, SeatMemory.fresh(seat));
            names.put(seat, f.name());
        }
        InMemoryJournal journal = new InMemoryJournal();
        List<GameRecord.RejectionRecord> rejections = new ArrayList<>();
        int commands = 0;
        int rounds = 0;
        int idleSweeps = 0;
        GameRecord.Outcome outcome = GameRecord.Outcome.STEP_CAP;
        Optional<String> stallFrame = Optional.empty();

        while (commands < config.stepCap()) {
            if (isOver(state)) {
                outcome = GameRecord.Outcome.FINISHED;
                break;
            }
            boolean acted = false;
            boolean engineFailed = false;
            for (PlayerId seat : bots.keySet()) {
                List<Command> legal;
                try {
                    legal = CommandKinds.choices(engine.legalCommands(state, seat));
                } catch (RuntimeException e) {
                    outcome = GameRecord.Outcome.ENGINE_ERROR;
                    stallFrame = Optional.of(describeFailure(e, state));
                    engineFailed = true;
                    break;
                }
                if (CommandKinds.waits(legal)) {
                    continue;
                }
                PlayerView view = engine.viewFor(state, seat);
                SeatInput input = new SeatInput(view, legal, commands);
                long d0 = System.nanoTime();
                Decision decision = bots.get(seat).decide(input, memories.get(seat));
                long wall = System.nanoTime() - d0;
                journal.record(toRecord(seat, commands, memories.get(seat).round(), decision, wall));
                sink.onDecision(seat, state, input, memories.get(seat), decision);
                ReduceResult result;
                try {
                    result = engine.reduce(state, decision.command());
                } catch (RuntimeException e) {
                    outcome = GameRecord.Outcome.ENGINE_ERROR;
                    stallFrame = Optional.of(describeFailure(e, state));
                    engineFailed = true;
                    break;
                }
                commands++;
                acted = true;
                switch (result) {
                    case ReduceResult.Refused refused -> {
                        rejections.add(new GameRecord.RejectionRecord(
                                seat, commands - 1, decision.command().toString(), refused.rejection()));
                        // Fall back to the first offered command so the game keeps moving; the
                        // rejection itself is the failure the record reports.
                        Command safe = legal.get(0);
                        if (engine.reduce(state, safe) instanceof ReduceResult.Reduced red) {
                            state = red.state();
                            memories.put(seat, memories.get(seat).afterCommand(safe));
                            int begun = feedEvents(red.events(), memories);
                            rounds += begun;
                            if (begun > 0) {
                                listener.onRound(rounds, state);
                            }
                        }
                    }
                    case ReduceResult.Reduced reduced -> {
                        decisions.onCommand(seat, state, decision.command());
                        state = reduced.state();
                        memories.put(seat, memories.get(seat).afterDecision(decision));
                        int begun = feedEvents(reduced.events(), memories);
                        rounds += begun;
                        if (begun > 0) {
                            listener.onRound(rounds, state);
                        }
                    }
                }
                break; // one command per sweep, then re-read who may act
            }
            if (engineFailed) {
                break;
            }
            if (!acted) {
                idleSweeps++;
                if (idleSweeps > 1) {
                    outcome = GameRecord.Outcome.STALLED;
                    stallFrame = Optional.of(topFrameDescription(state));
                    break;
                }
            } else {
                idleSweeps = 0;
            }
        }
        Set<PlayerId> winners = Set.of();
        Optional<engine.state.VictoryResolution> resolution = Optional.empty();
        if (!state.flow().stack().isEmpty() && state.flow().stack().get(0) instanceof Frame.GameOverFrame over) {
            winners = Set.copyOf(over.winners());
            resolution = Optional.of(over.resolution());
        }
        Map<PlayerId, Integer> cp = new LinkedHashMap<>();
        for (PlayerId seat : config.seats()) {
            cp.put(seat, state.players().get(seat).conquestPoints());
        }
        return new GameRecord(config.seed(), config.ruleset(), config.seats(), names, outcome, winners, resolution,
                cp, commands, rounds, stallFrame, rejections, System.nanoTime() - t0, journal.records());
    }

    private static boolean isOver(GameState state) {
        return !state.flow().stack().isEmpty() && state.flow().stack().get(0) instanceof Frame.GameOverFrame;
    }

    /** Redacts each event per seat and feeds it to that seat's memory; returns rounds begun. */
    private static int feedEvents(List<Event> events, Map<PlayerId, SeatMemory> memories) {
        int rounds = 0;
        for (Event event : events) {
            if (event instanceof Event.PlanningPhaseBegan) {
                rounds++;
            }
            for (Map.Entry<PlayerId, SeatMemory> e : memories.entrySet()) {
                e.setValue(e.getValue().afterEvent(EventRedactor.redact(event, e.getKey())));
            }
        }
        return rounds;
    }

    private static String describeFailure(RuntimeException e, GameState state) {
        StackTraceElement[] trace = e.getStackTrace();
        String where = trace.length > 0 ? trace[0].getClassName() + "." + trace[0].getMethodName() + ":" + trace[0].getLineNumber() : "?";
        return e.getClass().getSimpleName() + " at " + where + " in " + topFrameDescription(state);
    }

    private static String topFrameDescription(GameState state) {
        if (state.flow().stack().isEmpty()) {
            return "<empty stack>";
        }
        String s = state.flow().stack().get(0).toString();
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }

    private static DecisionRecord toRecord(PlayerId seat, long seq, int round, Decision decision, long wall) {
        List<DecisionRecord.ScoredCandidate> candidates = new ArrayList<>();
        int shown = 0;
        for (Candidate c : decision.candidates()) {
            if (shown++ >= 16) {
                break;
            }
            candidates.add(new DecisionRecord.ScoredCandidate(brief(c.command()), c.score()));
        }
        return new DecisionRecord(seat, seq, round, decision.cluster(), decision.provider(),
                brief(decision.command()), candidates, decision.playInstance(), wall);
    }

    /** A command as the journal prints it: its {@code toString}, cut at 160 characters. The seat client prints the same. */
    public static String brief(Command c) {
        String s = c.toString();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}
