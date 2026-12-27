package ai.strategist.context;

import ai.api.GameReview;
import ai.api.Notebook;
import java.util.List;

/** The {@link Notebook} as the model reads it: while it plays, and when it looks back at a finished game. */
public final class NotebookText {

    private NotebookText() {
    }

    /** The lessons to play by, for the end of the system prompt; empty if there are none for this seat. */
    public static String forPlay(Notebook notebook, String faction, List<String> opponents, boolean broodWar) {
        StringBuilder out = new StringBuilder();
        for (String section : Notebook.sections(faction, opponents)) {
            List<Notebook.Note> notes = notebook.in(section, broodWar).stream().filter(n -> !n.waiting()).toList();
            if (!notes.isEmpty()) {
                out.append("\n## ").append(Notebook.title(section)).append('\n');
                notes.forEach(n -> out.append("- ").append(n.text()).append(seen(n)).append('\n'));
            }
        }
        return out.isEmpty() ? "" : "\n# Notes from earlier games\n"
                + "Written by AI players after their games, for you. They are advice from a few games: the rules come first, and so does "
                + "what you see on this board.\n" + out;
    }

    private static String seen(Notebook.Note n) {
        return n.games() == 0 ? "" : " (" + n.games() + (n.games() == 1 ? " game" : " games") + (n.against() == 0 ? "" : ", " + n.against() + " against") + ")";
    }

    /** The user turn of a review: the game, the notebook, the task. */
    public static String forReview(GameReview review) {
        StringBuilder out = new StringBuilder("# The game is over\n")
                .append("You were ").append(review.seat()).append(" and played ").append(review.faction()).append(" against ")
                .append(String.join(", ", review.opponents())).append(". Your record of the game, as you saw it:\n\n")
                .append(review.record()).append("\n\n# The notebook now\n")
                .append("All AI players share it and read it before their games. A waiting note is not played by until a second game supports it.\n");
        for (String section : Notebook.sections(review.faction(), review.opponents())) {
            // A note for the other ruleset takes room too.
            long kept = review.notebook().notes().stream().filter(n -> n.section().equals(section) && !n.waiting()).count();
            out.append("\n## ").append(Notebook.title(section)).append(" [").append(section).append("], ")
                    .append(kept >= Notebook.SECTION_LIMIT ? "FULL" : kept + " of " + Notebook.SECTION_LIMIT).append('\n');
            for (Notebook.Note n : review.notebook().in(section, review.broodWar())) {
                out.append("- ").append(n.id()).append(": ").append(n.text()).append(" [").append(n.ruleset()).append(", supported by ").append(n.games())
                        .append(", contradicted by ").append(n.against()).append(n.pinned() ? ", fixed" : n.waiting() ? ", waiting" : "").append("]\n");
            }
        }
        return out.append("""

                # Your task
                This is not a plan. Look back at the game and say what the notebook should learn from it.

                What makes a lesson:
                - Judge decisions by what you knew when you took them, not by how the cards fell. A battle lost to a lucky card is no lesson, \
                and a bad plan that worked is no proof.
                - It must help in other games: say in which situation, what to do, and why. The planets differ from game to game, so do not name them.
                - It is about factions, units, numbers and timing. Never write about a player: not who they are, not how they like to play, not "player2".
                - Leave out what the rules, the strategy guide or an existing note already say, and what every good player knows.
                - An order the software refused or carried out wrongly is no lesson about the game.

                Work in this order:
                1. Read every note above against this game. CONFIRM a note only if the game really put it to the test and it held. CONTRADICT it if \
                following it was wrong here, or would have been. Most notes are not touched by one game.
                2. Is there a lesson no note has? If a note says nearly the same, CONFIRM that one. Otherwise ADD it, at most %d, %d characters each.
                3. If two notes say the same, MERGE them: note stays with the new text, other goes. At most one.
                4. In a section that is FULL, a new note needs room: REMOVE the least useful one, or leave it. At most one. Never touch a fixed note.

                No change at all is a good answer. For each change give the round and what happened in it.
                Answer with one JSON object {"changes": [...]}.
                """.formatted(Notebook.NEW_PER_REVIEW, Notebook.TEXT_LIMIT)).toString();
    }
}
