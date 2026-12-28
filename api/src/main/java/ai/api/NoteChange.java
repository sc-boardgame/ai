package ai.api;

/**
 * One change an AI proposes to the {@link Notebook}. Which fields count depends on {@code action};
 * the others are 0 or empty. One to one with an item of {@code lessons} in
 * {@code plan-schema.json}.
 *
 * @param note    the id of the note it is about, below 0 for one the seat has added in this game; {@code other} the one merged into it
 * @param because what in this game shows it
 */
public record NoteChange(Action action, long note, long other, String section, Notebook.Scope ruleset, String text, String because) {

    public enum Action { ADD, CONFIRM, CONTRADICT, MERGE, REMOVE }

    public NoteChange {
        section = section == null ? "" : section;
        ruleset = ruleset == null ? Notebook.Scope.ANY : ruleset;
        text = text == null ? "" : text;
        because = because == null ? "" : because;
    }
}
