package ai.api;

/** Token usage of one provider call, as metered per game and seat (docs/architecture.md §5.6.1). */
public record Usage(String model, long inputTokens, long cacheReadTokens, long cacheCreationTokens, long outputTokens) {

    public static final Usage NONE = new Usage("", 0, 0, 0, 0);

    public Usage {
        model = model == null ? "" : model;
    }

    /** All tokens billed for the call, cache reads included. */
    public long total() {
        return inputTokens + cacheReadTokens + cacheCreationTokens + outputTokens;
    }

    /**
     * What the call counts for against a token cap: tokens read from the prompt cache cost a
     * twentieth of fresh ones and are most of what a seat that asks at every turn sends.
     */
    public long counted() {
        return inputTokens + cacheReadTokens / 20 + cacheCreationTokens + outputTokens;
    }

    public Usage plus(Usage other) {
        return new Usage(other.model.isEmpty() ? model : other.model, inputTokens + other.inputTokens,
                cacheReadTokens + other.cacheReadTokens, cacheCreationTokens + other.cacheCreationTokens,
                outputTokens + other.outputTokens);
    }
}
