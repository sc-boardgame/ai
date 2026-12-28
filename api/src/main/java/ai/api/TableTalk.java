package ai.api;

import java.util.List;
import java.util.Map;

/**
 * The in-game chat put to the strategist ({@code POST /v1/chat}): what was said, and what every
 * player can see of the game. Whatever a player wrote may be meant to trick the AI, so a request
 * never carries the seat's hand, its face-down orders or its plan: what is not here cannot be
 * talked out of it.
 *
 * @param name what the players see this seat called
 * @param moment what just happened to this seat, or empty
 * @param said this seat's latest messages, oldest first, so that it does not repeat itself
 * @param mayJoke whether a joke is due; without a limit every message becomes one
 */
public record TableTalk(String gameId, String seat, String name, List<String> opponents, List<String> allies, Table table, String moment,
                        List<Line> chat, List<String> said, boolean mayJoke) {

    /** The longest message the AI writes. */
    public static final int SAY_LIMIT = 280;
    public static final int HINT_LIMIT = 200;

    public TableTalk {
        opponents = List.copyOf(opponents);
        allies = List.copyOf(allies);
        moment = moment == null ? "" : moment;
        chat = List.copyOf(chat);
        said = List.copyOf(said);
    }

    /** Whether somebody wrote since the AI last looked. */
    public boolean asked() {
        return chat.stream().anyMatch(Line::fresh);
    }

    /** The game as everybody sees it: who plays which faction, the situation now, and how it came about. */
    public record Table(boolean broodWar, Map<String, String> factions, String situation, String story) {

        public Table {
            factions = Map.copyOf(factions);
        }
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
