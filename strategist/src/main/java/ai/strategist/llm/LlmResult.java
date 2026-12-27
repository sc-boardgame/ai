package ai.strategist.llm;

import ai.api.Usage;

/**
 * What came back from one call: the stop reason in the Anthropic API's words, which the other
 * transports translate theirs to, the text of the response, the usage and the request id.
 */
public record LlmResult(String stopReason, String text, Usage usage, String requestId) {

    public static final String DONE = "end_turn";
    public static final String CUT = "max_tokens";
    public static final String REFUSAL = "refusal";

    public boolean refused() {
        return stopReason.equals(REFUSAL);
    }

    /** Whether the answer is whole: anything but the ordinary stop can leave a cut or empty text. */
    public boolean complete() {
        return stopReason.equals(DONE);
    }

    public boolean truncated() {
        return stopReason.equals(CUT);
    }
}
