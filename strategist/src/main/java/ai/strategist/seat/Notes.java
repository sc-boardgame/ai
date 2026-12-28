package ai.strategist.seat;

import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Notebook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What a seat has written down for the {@link Notebook} in one game. It stays with the seat until
 * the game is over, since it can tell what the seat holds. With a file it survives a restart of the container.
 */
public final class Notes {

    private record Kept(List<NoteChange> changes) {
    }

    private final Path file;
    /** The notes added are numbered from -1 down, so that the seat can take one back. */
    private final List<NoteChange> changes = new ArrayList<>();
    private int added;

    private Notes(Path file) {
        this.file = file;
    }

    public static Notes inMemory() {
        return new Notes(null);
    }

    /** Goes on with what is in the file. A file that cannot be read or written costs the memory of a restart, never the game. */
    public static Notes at(Path file) {
        Notes notes = new Notes(file);
        try {
            if (Files.exists(file)) {
                notes.changes.addAll(Json.read(Files.readString(file), Kept.class).changes());
                notes.added = notes.changes.stream().mapToInt(c -> (int) Math.max(0, -c.note())).max().orElse(0);
            }
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("the notes of this game cannot be read: " + e);
        }
        return notes;
    }

    /** Takes in what an answer wants written down. What is said last about a note counts. */
    synchronized void take(int round, List<NoteChange> lessons) {
        List<NoteChange> before = List.copyOf(changes);
        for (NoteChange c : lessons) {
            String because = (c.because() + " (written in round " + round + ")").trim();
            if (c.action() == NoteChange.Action.ADD) {
                if (!c.text().isBlank() && own().size() < Notebook.NEW_PER_GAME && own().stream().noneMatch(o -> o.text().equalsIgnoreCase(c.text()))) {
                    changes.add(new NoteChange(c.action(), -++added, 0, c.section(), c.ruleset(), c.text(), because));
                }
            } else if (c.note() > 0 || c.action() == NoteChange.Action.REMOVE) {
                changes.removeIf(o -> o.note() == c.note());
                if (c.note() > 0) {
                    changes.add(new NoteChange(c.action(), c.note(), c.other(), c.section(), c.ruleset(), c.text(), because));
                }
            }
        }
        if (!changes.equals(before)) {
            save();
        }
    }

    private List<NoteChange> own() {
        return changes.stream().filter(c -> c.action() == NoteChange.Action.ADD).toList();
    }

    private void save() {
        if (file != null) {
            try {
                Files.writeString(file, Json.write(new Kept(changes)));
            } catch (IOException e) {
                System.err.println("the notes of this game cannot be written: " + e);
            }
        }
    }

    /** What the seat is reminded of when it is asked again; empty if it has written nothing. */
    synchronized String text() {
        if (changes.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("\n\nWhat you have written in the notebook in this game; do not write it again:");
        for (NoteChange c : changes) {
            out.append("\n- ").append(c.note()).append(": ").append(c.action()).append(c.text().isEmpty() ? "" : " " + c.text());
        }
        return out.toString();
    }

    /** All of it, for whoever keeps the notebook. */
    public synchronized List<NoteChange> all() {
        return List.copyOf(changes);
    }
}
