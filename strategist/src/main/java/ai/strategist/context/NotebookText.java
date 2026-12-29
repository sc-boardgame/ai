package ai.strategist.context;

import ai.api.Notebook;
import java.util.List;

/** The {@link Notebook} as the model reads it, and how to write in it: the end of the system prompt. */
public final class NotebookText {

    private NotebookText() {
    }

    public static String of(Notebook notebook, String faction, List<String> opponents, boolean broodWar) {
        StringBuilder used = new StringBuilder();
        StringBuilder waiting = new StringBuilder();
        for (String section : Notebook.sections(faction, opponents)) {
            List<Notebook.Note> notes = notebook.in(section, broodWar);
            List<Notebook.Note> kept = notes.stream().filter(n -> !n.waiting()).toList();
            if (!kept.isEmpty()) {
                used.append("\n## ").append(Notebook.title(section)).append(" [").append(section).append(']')
                        .append(kept.size() >= Notebook.SECTION_LIMIT ? ", FULL" : "").append('\n');
                kept.forEach(n -> used.append("- ").append(line(n)));
            }
            notes.stream().filter(Notebook.Note::waiting).forEach(n -> waiting.append("- [").append(section).append("] ").append(line(n)));
        }
        StringBuilder out = new StringBuilder("\n# The notebook\n")
                .append("All AI players share it across games: you read what others wrote, and others will read what you write.\n");
        if (!used.isEmpty()) {
            out.append("The notes in use are advice from a few games: the rules come first, and so does what you see on this board.\n").append(used);
        }
        if (!waiting.isEmpty()) {
            out.append("\n## Seen in one game only\nTips, not yet proven. Where one fits this board and your plan loses little by it, try it: only a game that "
                    + "puts it to the test can confirm it. Where the board speaks against it, leave it.\n").append(waiting);
        }
        return out.append(WRITING).toString();
    }

    private static String line(Notebook.Note n) {
        return n.id() + ": " + n.text() + " (" + (n.pinned() ? "fixed" : n.games() + (n.games() == 1 ? " game" : " games"))
                + (n.against() == 0 ? "" : ", " + n.against() + " against") + ")\n";
    }

    private static final String WRITING = """

            ## Writing in it
            Write while you play. When something in this game has just shown you a lesson, put it into "lessons" of the plan you answer with, \
            whether it is the round's plan or a change to it. Look for one at the start of every round and after every battle. A whole game nearly \
            always teaches one to three; a single answer mostly has none, so the list is empty then. The plan comes first.
            Look at the notes above before you think of a new one: what this game says about them is worth as much as a new note. \
            A tip from one game counts as proven once a second game confirms it, and that is up to you.

            What makes a lesson:
            - It has happened: a battle was fought, a round paid out, an order turned out useless. What you hope for this round is no lesson yet.
            - Judge a decision by what you knew when you took it, not by how the cards fell. A battle lost to a lucky card is no lesson, and a bad \
            plan that worked is no proof.
            - It must help in other games: say in which situation, what to do, and why. The planets differ from game to game, so do not name them. \
              If it only holds with an optional rule of this game, name that rule.
            - It is about factions, units, numbers and timing. Never write about a player: not who they are, not how they like to play, not "player2".
            - Leave out what the rules, the strategy guide or a note already say, and what every good player knows.
            - An order the software refused or carried out wrongly is no lesson about the game.

            Keep it short and free of repeats. First look for a note above that says nearly the same:
            - CONFIRM it if this game put it to the test and it held, whether you or an opponent showed it. CONTRADICT it if following it was wrong \
            here, or would have been. Do this above all for the notes seen in one game only. Agreeing with a note is not enough.
            - ADD a note only if none says it, at most %d in the whole game, %d characters each.
            - MERGE two notes that say the same: note stays with the new text, other goes.
            - REMOVE the least useful note of a section that is FULL if yours is better. Never touch a fixed note.
            Notes you have added in this game are shown to you with a number below 0. If the game proves one wrong, REMOVE it by that number.
            """.formatted(Notebook.NEW_PER_GAME, Notebook.TEXT_LIMIT);
}
