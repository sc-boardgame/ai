package ai.strategist.claude;

import ai.api.CallKind;
import java.time.Duration;
import java.util.Map;

/**
 * Model, effort, timeout and output size per call kind (docs/architecture.md §5.6.1 "Models and
 * effort per call kind"): the deep plan on an Opus-class model at high effort with adaptive
 * thinking, the draft on a Sonnet-class model at low effort, the battle stance on Sonnet, the
 * reflection memo on Haiku. Model ids are the exact strings the API accepts, without date
 * suffixes; the defaults can be overridden per kind from the environment ({@code SC_MODEL_*}).
 */
public record ModelPolicy(Map<CallKind, Call> calls) {

    /** Effort as the API's {@code output_config.effort}; {@code NONE} sends no effort (Haiku). */
    public enum Effort { NONE, LOW, MEDIUM, HIGH }

    /**
     * {@code adaptiveThinking} sends {@code thinking: {type: adaptive}}; models that still take a
     * token budget (Haiku 4.5) run without thinking instead.
     */
    public record Call(String model, Effort effort, boolean adaptiveThinking, Duration timeout, long maxTokens) {
    }

    public static final String OPUS = "claude-opus-5";
    public static final String SONNET = "claude-sonnet-5";
    public static final String HAIKU = "claude-haiku-4-5";

    public static final ModelPolicy DEFAULT = new ModelPolicy(Map.of(
            CallKind.DEEP, new Call(OPUS, Effort.HIGH, true, Duration.ofSeconds(45), 8000),
            CallKind.DRAFT, new Call(SONNET, Effort.LOW, true, Duration.ofSeconds(8), 4000),
            CallKind.STANCE, new Call(SONNET, Effort.LOW, true, Duration.ofSeconds(8), 2000),
            CallKind.REFLECTION, new Call(HAIKU, Effort.NONE, false, Duration.ofSeconds(15), 1500)));

    public ModelPolicy {
        calls = Map.copyOf(calls);
    }

    public Call forKind(CallKind kind) {
        Call c = calls.get(kind);
        if (c == null) {
            throw new IllegalArgumentException("no model policy for " + kind);
        }
        return c;
    }

    /** The same policy with one kind's model id replaced. */
    public ModelPolicy withModel(CallKind kind, String model) {
        Call c = forKind(kind);
        Map<CallKind, Call> next = new java.util.EnumMap<>(calls);
        next.put(kind, new Call(model, c.effort(), c.adaptiveThinking(), c.timeout(), c.maxTokens()));
        return new ModelPolicy(next);
    }

    /**
     * The default policy with {@code SC_MODEL_DEEP}, {@code SC_MODEL_DRAFT}, {@code SC_MODEL_STANCE}
     * and {@code SC_MODEL_REFLECTION} applied where set.
     */
    public static ModelPolicy fromEnv(Map<String, String> env) {
        ModelPolicy p = DEFAULT;
        for (CallKind kind : CallKind.values()) {
            String value = env.get("SC_MODEL_" + kind.name());
            if (value != null && !value.isBlank()) {
                p = p.withModel(kind, value.trim());
            }
        }
        return p;
    }
}
