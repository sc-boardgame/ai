package ai.strategist;

import ai.api.GameReview;
import ai.api.TableTalk;
import ai.api.Usage;
import java.util.concurrent.CompletableFuture;

/**
 * Enforces the per-game token cap (docs/architecture.md §5.6 "Failure handling"): meters every
 * response of the wrapped strategist and, once the game's cap is reached, answers like
 * {@link NullStrategist} for the rest of that game — the seat is downgraded to the tactician-only
 * tier without anyone else noticing.
 */
public final class BudgetedStrategist implements Strategist {

    private final Strategist inner;
    private final TokenMeter meter;

    public BudgetedStrategist(Strategist inner, TokenMeter meter) {
        this.inner = inner;
        this.meter = meter;
    }

    public TokenMeter meter() {
        return meter;
    }

    @Override
    public CompletableFuture<PlanResponse> plan(PlanRequest request) {
        var r = request.report();
        if (meter.exhausted(r.gameId())) {
            return CompletableFuture.completedFuture(PlanResponse.NoPlan.of("token cap reached for game " + r.gameId()));
        }
        return inner.plan(request).thenApply(response -> {
            meter.add(r.gameId(), r.seat(), response.usage());
            return response;
        });
    }

    /** Counts towards the same cap as the plans: a seat that has used it up does not look back. */
    @Override
    public ReviewResponse review(GameReview review, Prompt prompt) {
        if (meter.exhausted(review.gameId())) {
            return ReviewResponse.none("token cap reached for game " + review.gameId());
        }
        ReviewResponse response = inner.review(review, prompt);
        meter.add(review.gameId(), review.seat(), response.usage());
        return response;
    }

    /** Counts towards the same cap as the plans, and may use only its share of it: nobody can talk a seat out of its thinking. */
    @Override
    public TalkResponse talk(TableTalk talk, Prompt prompt) {
        if (meter.exhausted(talk.gameId()) || meter.talkedOut(talk.gameId())) {
            return new TalkResponse(TableTalk.Answer.spent("the chat's tokens are used up for game " + talk.gameId()), Usage.NONE);
        }
        TalkResponse response = inner.talk(talk, prompt);
        meter.add(talk.gameId(), talk.seat(), response.usage());
        meter.addTalk(talk.gameId(), response.usage());
        return response;
    }

    @Override
    public String name() {
        return inner.name();
    }
}
