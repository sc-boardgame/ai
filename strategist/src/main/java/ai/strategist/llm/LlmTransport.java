package ai.strategist.llm;

/**
 * The injectable seam under {@link LlmStrategist}: sends one {@link LlmRequest} and returns
 * the {@link LlmResult}, or throws {@link ProviderException} for anything the SDK reports
 * (status errors, connection errors, timeouts). {@link AnthropicTransport} and {@link OpenAiTransport}
 * are the real ones; tests use a fake returning canned JSON.
 */
public interface LlmTransport extends AutoCloseable {

    LlmResult send(LlmRequest request) throws ProviderException;

    @Override
    default void close() {
    }

    /** A provider failure, with the HTTP status when there was one (0 otherwise). */
    final class ProviderException extends Exception {
        private static final long serialVersionUID = 1L;
        private final int status;

        public ProviderException(String message, int status, Throwable cause) {
            super(message, cause);
            this.status = status;
        }

        public ProviderException(String message, int status) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }
}
