package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Notebook;
import ai.brain.fixtures.Games;
import ai.strategist.fixtures.Reports;
import engine.catalog.Faction;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class NotebookTextTest {

    private static final Notebook NOTEBOOK = new Notebook(List.of(
            note(1, "battles", Notebook.Scope.ANY, "Attack last.", 3, false),
            note(2, "battles", Notebook.Scope.ANY, "Never seen twice.", 1, true),
            note(3, "battles", Notebook.Scope.BASE, "Base game only.", 2, false),
            note(4, "playing-kerrigan", Notebook.Scope.BROOD_WAR, "Hold the queen back.", 2, false),
            note(5, "against-raynor", Notebook.Scope.ANY, "He builds late.", 2, false),
            note(6, "against-mengsk", Notebook.Scope.ANY, "Not in this game.", 2, false)));

    private static Notebook.Note note(long id, String section, Notebook.Scope ruleset, String text, int games, boolean waiting) {
        return new Notebook.Note(id, section, ruleset, text, games, 0, false, waiting);
    }

    @Test
    void theModelSeesTheNotesForItsOwnGame() {
        String text = NotebookText.of(NOTEBOOK, "KERRIGAN", List.of("RAYNOR"), true);
        assertTrue(text.contains("## Battles [battles]\n- 1: Attack last. (3 games)\n"), text);
        assertTrue(text.contains("- 4: Hold the queen back.") && text.contains("## Against Raynor [against-raynor]\n- 5: He builds late."), text);
        for (String other : List.of("Base game only", "Not in this game", "FULL\n")) {
            assertFalse(text.contains(other), other);
        }
        var report = Reports.report();
        String prefix = new ContextBuilder(Games.CATALOG, NOTEBOOK).prompt(report).staticPrefix();
        assertTrue(prefix.startsWith(StaticPrefix.forFaction(Games.CATALOG, Faction.valueOf(report.faction()), report.broodWar())));
        assertTrue(prefix.contains("Attack last."));
    }

    /** A note is only proven by a second game that plays by it, so an AI told to leave it alone never could. */
    @Test
    void aNoteFromOneGameIsATipToTryAndToJudge() {
        String text = NotebookText.of(NOTEBOOK, "KERRIGAN", List.of("RAYNOR"), true);
        int tips = text.indexOf("## Seen in one game only\n");
        assertTrue(tips > 0 && text.indexOf("- [battles] 2: Never seen twice. (1 game)\n") > tips, text);
        assertTrue(text.contains("try it") && text.contains("above all for the notes seen in one game only"), text);
        assertFalse(text.contains("Do not play by these"), text);
    }

    @Test
    void itIsToldHowToWriteEvenInAnEmptyNotebook() {
        String text = NotebookText.of(Notebook.EMPTY, "KERRIGAN", List.of("RAYNOR"), true);
        assertTrue(text.contains("## Writing in it") && text.contains("at most 3 in the whole game, 250 characters each"), text);
        assertFalse(text.contains("notes in use") || text.contains("Seen in one game only"), text);
    }

    @Test
    void aFullSectionIsMarked() {
        Notebook full = new Notebook(IntStream.range(10, 20).mapToObj(i -> note(i, "opening", Notebook.Scope.ANY, "Opening " + i, 2, false)).toList());
        assertTrue(NotebookText.of(full, "KERRIGAN", List.of("RAYNOR"), true).contains("## Setup and opening [opening], FULL\n"));
    }
}
