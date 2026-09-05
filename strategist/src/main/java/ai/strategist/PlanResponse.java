package ai.strategist;

import ai.api.Plan;
import ai.api.Usage;

/**
 * An adapter's answer: a plan, or the reason there is none (docs/architecture.md §5.6 "Failure
 * handling": timeout, API error, refusal, malformed plan, cost cap — all "no plan this round").
 * {@code usage} is metered either way: tokens are billed even for a refusal.
 */
public sealed interface PlanResponse {

    Usage usage();

    record Planned(Plan plan) implements PlanResponse {
        @Override
        public Usage usage() {
            return plan.usage();
        }
    }

    record NoPlan(String reason, Usage usage) implements PlanResponse {
        public static NoPlan of(String reason) {
            return new NoPlan(reason, Usage.NONE);
        }
    }
}
