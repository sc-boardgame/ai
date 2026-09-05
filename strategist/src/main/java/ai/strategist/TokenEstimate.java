package ai.strategist;

/**
 * The offline token estimate used for budgets and tests: about four characters per token of
 * English prose and board text (docs/architecture.md §5.6.2). The provider's {@code usage} is the
 * truth once a call has been made.
 */
public final class TokenEstimate {

    private TokenEstimate() {
    }

    public static int of(String text) {
        return (text.length() + 3) / 4;
    }
}
