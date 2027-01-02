package ai.sim.postmortem;

import ai.brain.router.Cluster;
import ai.brain.reflex.CommandKinds;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.brain.wire.WireCodec;
import ai.sim.Arena;
import com.fasterxml.jackson.databind.JsonNode;
import engine.Engine;
import engine.ReduceResult;
import engine.command.Command;
import engine.event.Event;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.Ruleset;
import engine.state.Variant;
import engine.view.EventRedactor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.pcollections.HashTreePSet;
import org.pcollections.PSet;
import org.pcollections.TreePVector;

/**
 * Folds a real game back into full states and re-attaches the bot's own journal to it, so each
 * decision the bot made in that game can be rated with the truth (docs/architecture.md §5.9: the
 * game's journal plus the bot's journal reproduce the bot's decisions).
 *
 * <p><b>The server journal</b> is the game server's durable JSONL: a header line
 * {@code {"apiVersion":1,"players":[…],"ruleset":{"broodWar":…,"variants":[…]},"seed":…}} then one
 * {@code {"firstSeq":…,"eventCount":…,"command":{"@type":…}}} per committed command, in order —
 * exactly what {@code GameState.newGame} plus {@code Engine.reduce} refold (server
 * {@code host.JournalFold}). The bug-report issue's "server event log" carries the same commands.
 * <b>The bot journal</b> is the brain's {@code SC_JOURNAL} JSON lines ({@code system.md} §11).
 *
 * <p>Alignment walks the commands: each one the seat submitted is matched, in order, to the next
 * journal line whose {@code command} text equals the command's own ({@link Arena#brief}); lines
 * that match nothing are skipped (a rejected command is journaled but never committed), and
 * journaled candidates are matched back to the legal commands of the refolded state the same way,
 * and the journaled play instance goes back into the seat's memory with its placement — so the
 * memory at every decision is the one the bot had, and an arena game rated live and the same game
 * rated from its two journals give the same verdicts.
 */
public final class JournalReplay {

    /** One decision of the seat, re-attached to the full state it was made in. */
    public record Aligned(GameState before, PlayerId seat, SeatInput input, SeatMemory memory, Decision decision) {
    }

    /** A loaded server journal: who played, under which rules, from which seed, and every command in order. */
    public record Game(List<PlayerId> players, Ruleset ruleset, long seed, List<Command> commands) {
        public Game {
            players = List.copyOf(players);
            commands = List.copyOf(commands);
        }
    }

    /**
     * A refolded position: the full state before command {@code commands} of the game, every
     * seat's memory as the events so far have fed it, and the number of events committed — the
     * server's {@code seq} a seat deciding here would have seen.
     */
    public record Position(GameState state, Map<PlayerId, SeatMemory> memories, int commands, long seq) {
        public Position {
            memories = Map.copyOf(memories);
        }

        /** What {@code seat} would be handed to decide here. */
        public SeatInput inputFor(PlayerId seat, Engine engine) {
            return new SeatInput(engine.viewFor(state, seat), CommandKinds.choices(engine.legalCommands(state, seat)), seq);
        }
    }

    /** One line of the bot's journal, as far as alignment needs it. */
    public record Line(String seat, long seq, int round, Cluster cluster, String provider, String command,
                       List<ScoredText> candidates, Optional<String> playInstance) {
        public record ScoredText(String command, double score) {
        }
    }

    private JournalReplay() {
    }

    public static Game loadServerJournal(Path file) {
        List<String> lines = read(file);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("server journal has no header: " + file);
        }
        JsonNode header = parse(lines.get(0));
        List<PlayerId> players = new ArrayList<>();
        for (JsonNode p : header.path("players")) {
            players.add(new PlayerId(p.asText()));
        }
        JsonNode rs = header.path("ruleset");
        PSet<Variant> variants = HashTreePSet.empty();
        for (JsonNode v : rs.path("variants")) {
            variants = variants.plus(Variant.valueOf(v.asText()));
        }
        Ruleset ruleset = new Ruleset(rs.path("broodWar").asBoolean(false), variants);
        long seed = header.path("seed").asLong();
        List<Command> commands = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).isBlank()) {
                continue;
            }
            commands.add(WireCodec.decodeCommand(parse(lines.get(i)).get("command")));
        }
        return new Game(players, ruleset, seed, commands);
    }

    public static List<Line> loadBotJournal(Path file) {
        List<Line> out = new ArrayList<>();
        for (String line : read(file)) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode n = parse(line);
            List<Line.ScoredText> candidates = new ArrayList<>();
            for (JsonNode c : n.path("candidates")) {
                candidates.add(new Line.ScoredText(c.path("command").asText(), c.path("score").asDouble()));
            }
            out.add(new Line(n.path("seat").asText(), n.path("seq").asLong(), n.path("round").asInt(),
                    Cluster.valueOf(n.path("cluster").asText()), n.path("provider").asText(), n.path("command").asText(),
                    candidates, n.hasNonNull("playInstance") ? Optional.of(n.get("playInstance").asText()) : Optional.empty()));
        }
        return out;
    }

    /**
     * Refolds the first {@code commands} commands of {@code game} — the position a bug report's
     * journal was at just before the command at that index — feeding every seat's memory the way
     * the arena and the seat client do ({@code afterCommand} for the actor's own command,
     * {@code afterEvent} with each redacted event for everyone). Play instances are not on the
     * commands, so a planner's "continue plays in progress" may rank a little differently than it
     * did in the game (docs/fixing-bot-behaviour.md §5.3).
     */
    public static Position positionBefore(Game game, int commands, Engine engine) {
        if (commands < 0 || commands > game.commands().size()) {
            throw new IllegalArgumentException("command index " + commands + " outside 0.." + game.commands().size());
        }
        GameState state = GameState.newGame(TreePVector.from(game.players()), game.ruleset(), game.seed());
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        for (PlayerId p : game.players()) {
            memories.put(p, SeatMemory.fresh(p));
        }
        long seq = 0;
        for (int i = 0; i < commands; i++) {
            Command command = game.commands().get(i);
            PlayerId actor = actorOf(state, command, engine, game.players());
            ReduceResult result = engine.reduce(state, command);
            if (!(result instanceof ReduceResult.Reduced reduced)) {
                throw new IllegalStateException("command " + i + " refused on replay: " + command + " -> " + result);
            }
            memories.put(actor, memories.get(actor).afterCommand(command));
            for (Event e : reduced.events()) {
                seq++;
                for (Map.Entry<PlayerId, SeatMemory> m : memories.entrySet()) {
                    m.setValue(m.getValue().afterEvent(EventRedactor.redact(e, m.getKey())));
                }
            }
            state = reduced.state();
        }
        return new Position(state, memories, commands, seq);
    }

    /** Refolds {@code game} and attaches {@code seat}'s journal lines to the commands it submitted. */
    public static List<Aligned> align(Game game, List<Line> journal, PlayerId seat, Engine engine) {
        GameState state = GameState.newGame(TreePVector.from(game.players()), game.ruleset(), game.seed());
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        for (PlayerId p : game.players()) {
            memories.put(p, SeatMemory.fresh(p));
        }
        List<Line> ours = journal.stream().filter(l -> l.seat().equals(seat.leader())).toList();
        int cursor = 0;
        List<Aligned> out = new ArrayList<>();
        int index = 0;
        for (Command command : game.commands()) {
            PlayerId actor = actorOf(state, command, engine, game.players());
            Optional<Decision> matched = Optional.empty();
            if (actor.equals(seat)) {
                String text = Arena.brief(command);
                int match = -1;
                for (int i = cursor; i < ours.size(); i++) {
                    if (ours.get(i).command().equals(text)) {
                        match = i;
                        break;
                    }
                }
                if (match >= 0) {
                    Line line = ours.get(match);
                    cursor = match + 1;
                    List<Command> legal = engine.legalCommands(state, seat);
                    Map<String, Command> byText = new HashMap<>();
                    for (Command c : legal) {
                        byText.putIfAbsent(Arena.brief(c), c);
                    }
                    List<Candidate> candidates = new ArrayList<>();
                    boolean chosenListed = false;
                    for (Line.ScoredText c : line.candidates()) {
                        Command cmd = c.command().equals(text) ? command : byText.get(c.command());
                        if (cmd != null) {
                            candidates.add(new Candidate(cmd, c.score()));
                            chosenListed |= cmd.equals(command);
                        }
                    }
                    if (!chosenListed) {
                        candidates.add(0, new Candidate(command, Double.NaN));
                    }
                    Decision decision = new Decision(command, line.cluster(), line.provider(), candidates, line.playInstance());
                    SeatInput input = new SeatInput(engine.viewFor(state, seat), legal, line.seq());
                    out.add(new Aligned(state, seat, input, memories.get(seat), decision));
                    matched = Optional.of(decision);
                }
            }
            ReduceResult result = engine.reduce(state, command);
            if (!(result instanceof ReduceResult.Reduced reduced)) {
                throw new IllegalStateException("command " + index + " refused on replay: " + command + " -> " + result);
            }
            // The journal's play instance goes back into memory with the command, as afterDecision put it there in the game.
            memories.put(actor, matched.map(d -> memories.get(actor).afterDecision(d)).orElseGet(() -> memories.get(actor).afterCommand(command)));
            for (Event e : reduced.events()) {
                for (Map.Entry<PlayerId, SeatMemory> m : memories.entrySet()) {
                    m.setValue(m.getValue().afterEvent(EventRedactor.redact(e, m.getKey())));
                }
            }
            state = reduced.state();
            index++;
        }
        return out;
    }

    /** The seat a command belongs to: the one it is legal for (every command names its player, but the sealed type has no accessor). */
    private static PlayerId actorOf(GameState state, Command command, Engine engine, List<PlayerId> players) {
        for (PlayerId p : players) {
            if (engine.legalCommands(state, p).contains(command)) {
                return p;
            }
        }
        // A composed command (a payment, a discard) is not in the offered list: read the player off its text.
        String text = command.toString();
        for (PlayerId p : players) {
            if (text.contains("PlayerId[leader=" + p.leader() + "]")) {
                return p;
            }
        }
        throw new IllegalStateException("no seat may submit " + command);
    }

    private static List<String> read(Path file) {
        try {
            return Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static JsonNode parse(String line) {
        try {
            return WireCodec.mapper().readTree(line);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
