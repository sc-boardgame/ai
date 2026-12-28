package ai.strategist.seat;

import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What a seat has written down for the {@link Notebook} in one game. With a file it survives a
 * restart of the container.
 */
public final class Notes {

    /**
     * Everything written so far, oldest first. It only grows, so whoever keeps the notebook reads on
     * from where they stopped; a new {@code id} means that it began anew. A note the seat takes back
     * is a {@code REMOVE} with that note's own number, section and text.
     */
    public record Log(String id, List<NoteChange> changes) {
        public Log {
            changes = List.copyOf(changes);
        }
    }

    private final Path file;
    private final String id;
    private final List<NoteChange> log = new ArrayList<>();
    /** What of it holds. The notes added are numbered from -1 down, so that the seat can take one back. */
    private final List<NoteChange> now = new ArrayList<>();

    private Notes(Path file, Log before) {
        this.file = file;
        this.id = before.id();
        before.changes().forEach(this::write);
    }

    public static Notes inMemory() {
        return new Notes(null, empty());
    }

    private static Log empty() {
        return new Log(UUID.randomUUID().toString(), List.of());
    }

    /** Goes on with what is in the file. A file that cannot be read or written costs the memory of a restart, never the game. */
    public static Notes at(Path file) {
        try {
            if (Files.exists(file)) {
                return new Notes(file, Json.read(Files.readString(file), Log.class));
            }
        } catch (IOException | IllegalArgumentException | NullPointerException e) {
            System.err.println("the notes of this game cannot be read: " + e);
        }
        return new Notes(file, empty());
    }

    /**
     * Takes in what an answer wants written down. What is said last about a note counts.
     *
     * @param when goes with the reason, for whoever reads the notebook
     */
    synchronized void take(String when, List<NoteChange> lessons) {
        int before = log.size();
        for (NoteChange c : lessons) {
            String because = (c.because() + " (" + when + ")").trim();
            NoteChange known = now.stream().filter(o -> o.note() == c.note()).findFirst().orElse(null);
            if (c.action() == NoteChange.Action.ADD) {
                List<NoteChange> own = now.stream().filter(o -> o.action() == NoteChange.Action.ADD).toList();
                if (!c.text().isBlank() && own.size() < Notebook.NEW_PER_GAME && own.stream().noneMatch(o -> o.text().equalsIgnoreCase(c.text()))) {
                    long number = -1 - log.stream().filter(o -> o.action() == NoteChange.Action.ADD).count();
                    write(new NoteChange(c.action(), number, 0, c.section(), c.ruleset(), c.text(), because));
                }
            } else if (c.note() > 0 && (known == null || known.action() != c.action())) {
                write(new NoteChange(c.action(), c.note(), c.other(), c.section(), c.ruleset(), c.text(), because));
            } else if (c.note() < 0 && c.action() == NoteChange.Action.REMOVE && known != null) {
                write(new NoteChange(c.action(), c.note(), 0, known.section(), known.ruleset(), known.text(), because));
            }
        }
        if (log.size() > before) {
            save();
        }
    }

    private void write(NoteChange c) {
        log.add(c);
        now.removeIf(o -> o.note() == c.note());
        if (c.note() > 0 || c.action() == NoteChange.Action.ADD) {
            now.add(c);
        }
    }

    private void save() {
        if (file != null) {
            try {
                Files.writeString(file, Json.write(log()));
            } catch (IOException e) {
                System.err.println("the notes of this game cannot be written: " + e);
            }
        }
    }

    /** What the seat is reminded of when it is asked again; empty if it has written nothing. */
    synchronized String text() {
        if (now.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("\n\nWhat you have written in the notebook in this game; do not write it again:");
        for (NoteChange c : now) {
            out.append("\n- ").append(c.note()).append(": ").append(c.action()).append(c.text().isEmpty() ? "" : " " + c.text());
        }
        return out.toString();
    }

    /** What holds of it by now. */
    public synchronized List<NoteChange> all() {
        return List.copyOf(now);
    }

    public synchronized Log log() {
        return new Log(id, log);
    }
}
