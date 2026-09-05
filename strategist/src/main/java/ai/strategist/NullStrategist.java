package ai.strategist;

import java.util.concurrent.CompletableFuture;

/**
 * The strategist that never has a plan (docs/architecture.md §5.6.1): the Medium tier and below,
 * and the fallback once a game's token cap is spent. The doctrine's scripted defaults do the
 * planning.
 */
public final class NullStrategist implements Strategist {

    public static final NullStrategist INSTANCE = new NullStrategist();

    @Override
    public CompletableFuture<PlanResponse> plan(PlanRequest request) {
        return CompletableFuture.completedFuture(PlanResponse.NoPlan.of("null strategist"));
    }

    @Override
    public String name() {
        return "null";
    }
}
