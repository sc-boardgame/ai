package ai.strategist.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.api.NoteChange;
import ai.api.NoteChange.Action;
import ai.api.Notebook;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesTest {

    private static NoteChange add(String text) {
        return new NoteChange(Action.ADD, 0, 0, "battles", Notebook.Scope.ANY, text, "");
    }

    private static NoteChange about(Action action, long note) {
        return new NoteChange(action, note, 0, "", Notebook.Scope.ANY, "", "");
    }

    private static List<String> written(Notes notes) {
        return notes.all().stream().map(c -> c.note() + " " + c.action() + " " + c.text()).toList();
    }

    @Test
    void addsAFewNotesAndEachOnce() {
        Notes notes = Notes.inMemory();
        notes.take("round 1", List.of(add("one"), add("One"), add(" "), add("two")));
        notes.take("round 2", List.of(add("three"), add("four")));
        assertEquals(List.of("-1 ADD one", "-2 ADD two", "-3 ADD three"), written(notes));
    }

    @Test
    void takesBackItsOwnNoteAndMakesRoomForAnother() {
        Notes notes = Notes.inMemory();
        notes.take("round 1", List.of(add("one"), add("two"), add("three")));
        notes.take("round 3", List.of(about(Action.REMOVE, -2), add("four")));
        assertEquals(List.of("-1 ADD one", "-3 ADD three", "-4 ADD four"), written(notes));
        notes.take("round 3", List.of(about(Action.CONFIRM, -1), about(Action.CONFIRM, 0)));
        assertEquals(3, notes.all().size(), "it cannot vouch for itself");
        NoteChange back = notes.log().changes().get(3);
        assertEquals("REMOVE -2 battles two", back.action() + " " + back.note() + " " + back.section() + " " + back.text());
        assertEquals(5, notes.log().changes().size());
    }

    @Test
    void whatIsSaidLastAboutANoteCounts() {
        Notes notes = Notes.inMemory();
        notes.take("round 1", List.of(about(Action.CONFIRM, 7), about(Action.CONFIRM, 8)));
        notes.take("round 4", List.of(about(Action.CONTRADICT, 7)));
        assertEquals(List.of("8 CONFIRM ", "7 CONTRADICT "), written(notes));
        assertEquals("(round 4)", notes.all().get(1).because());
    }

    @Test
    void theSameOpinionTwiceIsLoggedOnce() {
        Notes notes = Notes.inMemory();
        notes.take("round 1", List.of(about(Action.CONFIRM, 7)));
        notes.take("round 2", List.of(about(Action.CONFIRM, 7), about(Action.REMOVE, -1)));
        assertEquals(1, notes.log().changes().size());
    }

    @Test
    void survivesARestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("notes.json");
        Notes.at(file).take("round 1", List.of(add("one"), about(Action.CONFIRM, 7)));
        Notes again = Notes.at(file);
        again.take("round 2", List.of(add("two")));
        assertEquals(List.of("-1 ADD one", "7 CONFIRM ", "-2 ADD two"), written(Notes.at(file)));
        assertEquals(again.log(), Notes.at(file).log());
        Files.writeString(file, "nonsense");
        assertEquals(List.of(), Notes.at(file).all());
    }

    @Test
    void aFileItCannotWriteCostsNothing(@TempDir Path dir) {
        Notes notes = Notes.at(dir.resolve("missing").resolve("notes.json"));
        notes.take("round 1", List.of(add("one")));
        assertEquals(1, notes.all().size());
    }
}
