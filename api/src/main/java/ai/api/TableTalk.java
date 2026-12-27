package ai.api;

import java.util.List;

/**
 * The in-game chat put to the strategist ({@code POST /v1/chat}): what was said, and what every
 * player can see of the game. Whatever a player wrote may be meant to trick the AI, so a request
 * never carries the seat's hand, its face-down orders or its plan: what is not here cannot be
 * talked out of it.
 *
 * @param moment what just happened to this seat, or empty
 */
public record TableTalk(String gameId, String seat, String faction, List<String> opponents, List<String> allies, String board, String moment, List<Line> chat) {

    /** The longest message the AI writes. */
    public static final int SAY_LIMIT = 240;
    public static final int HINT_LIMIT = 200;

    public TableTalk {
        opponents = List.copyOf(opponents);
        allies = List.copyOf(allies);
        moment = moment == null ? "" : moment;
        chat = List.copyOf(chat);
    }

    /** One message; {@code fresh} if it came after the AI last looked. */
    public record Line(String from, boolean ai, boolean fresh, String text) {
    }

    /**
     * What to say, empty for nothing, and what the seat should keep in mind of the others' advice.
     * {@code why} says why there is no answer; {@code spent} that there will be none any more.
     */
    public record Answer(String say, String hint, String why, boolean spent) {

        public Answer {
            say = say == null ? "" : say;
            hint = hint == null ? "" : hint;
            why = why == null ? "" : why;
        }

        public static Answer none(String why) {
            return new Answer("", "", why, false);
        }

        public static Answer spent(String why) {
            return new Answer("", "", why, true);
        }
    }
}
