package ai.strategist.llm;

import ai.api.CallKind;
import java.time.Duration;
import java.util.Map;

/**
 * Model, effort, timeout and output size per call kind (docs/architecture.md §5.6.1). All kinds
 * run on the round plan's model, so that they read the prompt cache it wrote, and think as hard as
 * it does; only the repair, which has to fix what it is told, runs at low effort. Overridable per kind
 * from the environment ({@code SC_MODEL_*}, {@code SC_EFFORT_*}). The in-game chat has a small model
 * of its own ({@code SC_MODEL_CHAT}).
 */
public record ModelPolicy(Map<CallKind, Call> calls, String chatModel) {

    /** How hard the model thinks; {@code NONE} sends no effort and leaves it to the provider. */
    public enum Effort { NONE, LOW, MEDIUM, HIGH }

    /**
     * {@code adaptiveThinking} sends {@code thinking: {type: adaptive}} to Claude; its models that
     * still take a token budget run without thinking instead. The other providers do not read it.
     */
    public record Call(String model, Effort effort, boolean adaptiveThinking, Duration timeout, long maxTokens) {
    }

    /** The policy with every kind on this model, and the chat on the small one. */
    public static ModelPolicy of(String model, String chatModel) {
        return new ModelPolicy(Map.of(
                CallKind.DEEP, new Call(model, Effort.MEDIUM, true, Duration.ofSeconds(60), 16000),
                CallKind.REVISE, new Call(model, Effort.MEDIUM, true, Duration.ofSeconds(60), 16000),
                CallKind.REPAIR, new Call(model, Effort.LOW, true, Duration.ofSeconds(30), 8000),
                CallKind.CHOICE, new Call(model, Effort.MEDIUM, true, Duration.ofSeconds(45), 8000)), chatModel);
    }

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

    /** Looking back at a finished game: as the round's plan, but nobody waits for it. */
    public Call forReview() {
        Call c = forKind(CallKind.DEEP);
        return new Call(c.model(), c.effort(), c.adaptiveThinking(), Duration.ofMinutes(3), c.maxTokens());
    }

    /** The in-game chat: a small model, which needs a thought to tell whether it is meant. */
    public Call forTalk() {
        return new Call(chatModel, Effort.MEDIUM, true, Duration.ofSeconds(30), 4000);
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
        return new ModelPolicy(next, chatModel);
    }

    /**
     * The policy on the provider's default models with {@code SC_MODEL_<KIND>} and {@code SC_EFFORT_<KIND>} applied where
     * set — {@code SC_MODEL_DEEP=claude-sonnet-5-6 SC_EFFORT_DEEP=low}, for instance. What is
     * chosen for the plan holds for the other kinds too, unless they name their own; the repair
     * keeps its low effort.
     *
     * <p>An effort this enum does not know is a configuration mistake and is raised as one, rather
     * than silently leaving the default: a seat asked to think less and told nothing would keep
     * spending at the default, and the bill is the only place that would show it. An unknown
     * MODEL cannot be caught here — only the provider knows which ids exist — so it is left to the
     * first call, which fails with the provider's own message.
     */
    public static ModelPolicy fromEnv(String defaultModel, String defaultChatModel, Map<String, String> env) {
        String chat = env.get("SC_MODEL_CHAT");
        ModelPolicy p = of(defaultModel, chat == null || chat.isBlank() ? defaultChatModel : chat.trim());
        for (CallKind kind : CallKind.values()) {
            String model = env.get("SC_MODEL_" + kind.name());
            if (model == null || model.isBlank()) {
                model = env.get("SC_MODEL_DEEP");
            }
            if (model != null && !model.isBlank()) {
                p = p.withModel(kind, model.trim());
            }
            String effort = env.get("SC_EFFORT_" + kind.name());
            if ((effort == null || effort.isBlank()) && kind != CallKind.REPAIR && kind != CallKind.DEEP) {
                effort = env.get("SC_EFFORT_DEEP");
            }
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
