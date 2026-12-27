package ai.strategist.client;

import ai.api.GameReview;
import ai.api.Plan;
import ai.api.SituationReport;
import ai.api.TableTalk;
import java.time.Duration;
import java.util.Optional;

/**
 * The brain's side of the §7.5 API (docs/architecture.md §7.5): ask for one plan and wait for it.
 * {@link HttpStrategistClient} talks to the strategist container; {@link InProcessStrategistClient}
 * binds a {@code Scheduler} directly (the arena and tests). Neither ever throws into a decision: a
 * failure is an answer without a plan that says why.
 */
@FunctionalInterface
public interface StrategistClient {

    /** A plan, or the reason there is none. */
    record Answer(Optional<Plan> plan, String why) {
        public static Answer of(Plan plan) {
            return new Answer(Optional.of(plan), "");
        }

        public static Answer none(String why) {
            return new Answer(Optional.empty(), why);
        }
    }

    /** Asks for the plan {@code report} calls for and waits up to {@code patience} for it. */
    Answer ask(SituationReport report, Duration patience);

    /** Sends a finished game to be looked back at and waits for what was learned from it. */
    default GameReview.Answer review(GameReview review, Duration patience) {
        return GameReview.Answer.none("no API key");
    }

    /** Puts the in-game chat to the strategist and waits for what to say. */
    default TableTalk.Answer talk(TableTalk talk, Duration patience) {
        return TableTalk.Answer.none("no API key");
    }

    /** A client with no strategist behind it. */
    StrategistClient NONE = (report, patience) -> Answer.none("no API key");
}
