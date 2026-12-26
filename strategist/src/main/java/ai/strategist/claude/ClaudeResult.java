package ai.strategist.claude;

import ai.api.Usage;

/**
 * What came back from one call: the stop reason as the API names it ({@code end_turn},
 * {@code max_tokens}, {@code refusal}, …), the text of the response, the usage and the request id.
 */
public record ClaudeResult(String stopReason, String text, Usage usage, String requestId) {

    public boolean refused() {
        return stopReason.equals("refusal");
    }

    /** Whether the answer is whole: anything but the ordinary stop can leave a cut or empty text. */
    public boolean complete() {
        return stopReason.equals("end_turn");
    }

    public boolean truncated() {
        return stopReason.equals("max_tokens");
    }
}
