package ai.strategist;

import ai.api.GameReview;
import ai.api.TableTalk;
import java.util.concurrent.CompletableFuture;

/**
 * The strategist port (docs/architecture.md §5.6.1): {@code plan}, asynchronous so
 * the scheduler of §5.10 can run it on the opponents' time and cancel it when its assumptions are
 * invalidated. Adapters: {@link ai.strategist.llm.LlmStrategist} (a provider's model), {@link RecordedStrategist}
 * (journaled responses), {@link NullStrategist} (no plan, ever).
 */
public interface Strategist {

    /**
     * Computes a plan for the request. Never throws: a provider failure, refusal or malformed plan
     * completes the future with {@link PlanResponse.NoPlan}. Cancelling the future asks the adapter
     * to stop, on a best-effort basis.
     */
    CompletableFuture<PlanResponse> plan(PlanRequest request);

    /** Looks back at a finished game. Waits for the answer and never throws, as {@link #plan} never does. */
    default ReviewResponse review(GameReview review, Prompt prompt) {
        return ReviewResponse.none("nobody thinks for this seat");
    }

    /** Answers the in-game chat. Waits for the answer and never throws, as {@link #plan} never does. */
    default TalkResponse talk(TableTalk talk, Prompt prompt) {
        return TalkResponse.none("nobody thinks for this seat");
    }

    /** The adapter's name, for the journal. */
    String name();
}
