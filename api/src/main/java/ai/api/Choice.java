package ai.api;

import java.util.List;

/**
 * The strategist's answer to a {@link SituationReport.Question}: the numbers of the options it
 * takes, in the order they are carried out, and why. One to one with {@code choice-schema.json}.
 */
public record Choice(String why, List<Integer> picks) {

    /** The body of an answer that is a plan instead. */
    public static final Choice NONE = new Choice("", List.of());

    public Choice {
        why = why == null ? "" : why;
        picks = picks == null ? List.of() : List.copyOf(picks);
    }
}
