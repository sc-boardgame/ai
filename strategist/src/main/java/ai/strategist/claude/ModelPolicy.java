package ai.strategist.claude;

import ai.api.CallKind;
import java.time.Duration;
import java.util.Map;

/**
 * Model, effort, timeout and output size per call kind (docs/architecture.md §5.6.1). The round's
 * plan and its repair run on the same model, so that the repair reads the prompt cache the plan
 * wrote; the repair only has to fix what it is told, so it runs at low effort. Overridable per kind
 * from the environment ({@code SC_MODEL_*}, {@code SC_EFFORT_*}).
 */
public record ModelPolicy(Map<CallKind, Call> calls) {

    /** Effort as the API's {@code output_config.effort}; {@code NONE} sends no effort. */
    public enum Effort { NONE, LOW, MEDIUM, HIGH }

    /**
     * {@code adaptiveThinking} sends {@code thinking: {type: adaptive}}; models that still take a
     * token budget run without thinking instead.
     */
    public record Call(String model, Effort effort, boolean adaptiveThinking, Duration timeout, long maxTokens) {
    }

    public static final String OPUS = "claude-opus-5-6";

    public static final ModelPolicy DEFAULT = new ModelPolicy(Map.of(
            CallKind.DEEP, new Call(OPUS, Effort.MEDIUM, true, Duration.ofSeconds(45), 16000),
            CallKind.REPAIR, new Call(OPUS, Effort.LOW, true, Duration.ofSeconds(20), 8000)));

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
        return with(kind, new Call(model, c.effort(), c.adaptiveThinking(), c.timeout(), c.maxTokens()));
    }

    /** The same policy with one kind's effort replaced. */
    public ModelPolicy withEffort(CallKind kind, Effort effort) {
        Call c = forKind(kind);
        return with(kind, new Call(c.model(), effort, c.adaptiveThinking(), c.timeout(), c.maxTokens()));
    }

    private ModelPolicy with(CallKind kind, Call call) {
        Map<CallKind, Call> next = new java.util.EnumMap<>(calls);
        next.put(kind, call);
        return new ModelPolicy(next);
    }

    /**
     * The default policy with {@code SC_MODEL_<KIND>} and {@code SC_EFFORT_<KIND>} applied where
     * set — {@code SC_MODEL_DEEP=claude-sonnet-5-6 SC_EFFORT_DEEP=low}, for instance. A model chosen
     * for the plan holds for its repair too, unless the repair names its own.
     *
     * <p>An effort this enum does not know is a configuration mistake and is raised as one, rather
     * than silently leaving the default: a seat asked to think less and told nothing would keep
     * spending at the default, and the bill is the only place that would show it. An unknown
     * MODEL cannot be caught here — only the provider knows which ids exist — so it is left to the
     * first call, which fails with the provider's own message.
     */
    public static ModelPolicy fromEnv(Map<String, String> env) {
        ModelPolicy p = DEFAULT;
        for (CallKind kind : CallKind.values()) {
            String model = env.get("SC_MODEL_" + kind.name());
            if ((model == null || model.isBlank()) && kind == CallKind.REPAIR) {
                model = env.get("SC_MODEL_DEEP");
            }
            if (model != null && !model.isBlank()) {
                p = p.withModel(kind, model.trim());
            }
            String effort = env.get("SC_EFFORT_" + kind.name());
            if (effort != null && !effort.isBlank()) {
                p = p.withEffort(kind, effortNamed(effort.trim(), kind));
            }
        }
        return p;
    }

    private static Effort effortNamed(String value, CallKind kind) {
        try {
            return Effort.valueOf(value.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "SC_EFFORT_" + kind.name() + "=" + value + " is not one of " + java.util.Arrays.toString(Effort.values()), e);
        }
    }
}
