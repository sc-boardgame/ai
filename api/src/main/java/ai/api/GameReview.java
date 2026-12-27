package ai.api;

import java.util.List;

/**
 * A finished game for the strategist to learn from ({@code POST /v1/review}): the seat's own record
 * of it and the notebook as it is now, notes that wait included.
 */
public record GameReview(String gameId, String seat, String faction, List<String> opponents, boolean broodWar, String record, Notebook notebook) {

    public GameReview {
        opponents = List.copyOf(opponents);
    }

    /** The changes to make, or {@code why} there is no answer. No changes and no reason: nothing was learned. */
    public record Answer(boolean answered, String why, List<NoteChange> changes) {

        public Answer {
            changes = changes == null ? List.of() : List.copyOf(changes);
        }

        public static Answer of(List<NoteChange> changes) {
            return new Answer(true, "", changes);
        }

        public static Answer none(String why) {
            return new Answer(false, why, List.of());
        }
    }
}
