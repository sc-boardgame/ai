package ai.strategist;

import ai.api.GameReview;
import ai.api.Usage;

/** An adapter's answer to a review, with what it cost: metered as a {@link PlanResponse} is. */
public record ReviewResponse(GameReview.Answer answer, Usage usage) {

    public static ReviewResponse none(String why) {
        return new ReviewResponse(GameReview.Answer.none(why), Usage.NONE);
    }
}
