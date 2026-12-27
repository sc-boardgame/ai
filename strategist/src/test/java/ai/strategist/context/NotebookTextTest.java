package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.GameReview;
import ai.api.Notebook;
import ai.brain.fixtures.Games;
import ai.strategist.Prompt;
import ai.strategist.fixtures.Reports;
import engine.catalog.Faction;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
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
    void theModelPlaysByTheNotesForItsOwnGame() {
        var report = Reports.report();
        String plain = new ContextBuilder(Games.CATALOG).prompt(report).staticPrefix();
        assertEquals(StaticPrefix.forFaction(Games.CATALOG, Faction.valueOf(report.faction()), report.broodWar()), plain, "nothing is added without notes");
        String text = NotebookText.forPlay(NOTEBOOK, "KERRIGAN", List.of("RAYNOR"), true);
        assertTrue(text.contains("## Battles\n- Attack last. (3 games)\n"), text);
        assertTrue(text.contains("Hold the queen back.") && text.contains("## Against Raynor\n- He builds late."), text);
        for (String other : List.of("Never seen twice", "Base game only", "Not in this game")) {
            assertFalse(text.contains(other), other);
        }
        String prefix = new ContextBuilder(Games.CATALOG, NOTEBOOK).prompt(report).staticPrefix();
        assertTrue(prefix.startsWith(plain) && prefix.contains("Attack last."));
    }

    @Test
    void aReviewShowsTheGameAndEveryNoteWithItsNumber() {
        Notebook full = new Notebook(Stream.concat(NOTEBOOK.notes().stream(),
                IntStream.range(10, 20).mapToObj(i -> note(i, "opening", Notebook.Scope.ANY, "Opening " + i, 2, false))).toList());
        Prompt p = new ContextBuilder(Games.CATALOG, NOTEBOOK)
                .prompt(new GameReview("g", "player1", "KERRIGAN", List.of("RAYNOR"), true, "=== Round 1", full));
        String text = p.userText();
        assertTrue(text.contains("You were player1 and played KERRIGAN against RAYNOR.") && text.contains("=== Round 1"), text);
        assertTrue(text.contains("## Setup and opening [opening], FULL"), text);
        assertTrue(text.contains("## Battles [battles], 2 of 10\n- 1: Attack last. [ANY, supported by 3, contradicted by 0]\n- 2: Never seen twice. "
                + "[ANY, supported by 1, contradicted by 0, waiting]"), text);
        assertFalse(text.contains("Base game only") || text.contains("Not in this game"), text);
        assertTrue(p.staticPrefix().contains("Attack last."), "the prefix the game was played with");
    }
}
