package ai.strategist;

import ai.api.SituationReport;

/**
 * What an adapter is handed: the situation and the prompt the {@link ai.strategist.context.ContextBuilder}
 * assembled from it (docs/architecture.md §5.6.2). Adapters that do not prompt a model
 * ({@link RecordedStrategist}, {@link NullStrategist}) read only the report.
 */
public record PlanRequest(SituationReport report, Prompt prompt) {

    /** A request with an empty prompt, for adapters that never read one. */
    public static PlanRequest of(SituationReport report) {
        return new PlanRequest(report, Prompt.EMPTY);
    }
}
