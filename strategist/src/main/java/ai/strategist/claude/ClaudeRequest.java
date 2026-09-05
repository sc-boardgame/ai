package ai.strategist.claude;

import java.time.Duration;

/**
 * One provider call as the adapter shapes it (docs/architecture.md §5.6.1 "the adapter is
 * deliberately thin"): the model and effort, the system prefix (cached from its end), the user
 * text, the JSON schema for structured output, the output cap and the timeout.
 */
public record ClaudeRequest(
        String model,
        ModelPolicy.Effort effort,
        boolean adaptiveThinking,
        String systemPrefix,
        String userText,
        String schemaJson,
        long maxTokens,
        Duration timeout) {
}
