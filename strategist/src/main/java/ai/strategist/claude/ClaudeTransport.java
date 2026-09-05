package ai.strategist.claude;

/**
 * The injectable seam under {@link ClaudeStrategist}: sends one {@link ClaudeRequest} and returns
 * the {@link ClaudeResult}, or throws {@link ProviderException} for anything the SDK reports
 * (status errors, connection errors, timeouts). {@link SdkTransport} is the real one; tests use a
 * fake returning canned JSON.
 */
public interface ClaudeTransport extends AutoCloseable {

    ClaudeResult send(ClaudeRequest request) throws ProviderException;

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
