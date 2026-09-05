package ai.strategist;

/**
 * An assembled prompt in the three tiers of docs/architecture.md §5.6.2: the static prefix
 * (per faction and ruleset; the cache breakpoint goes after it), the slow tier (per round) and the
 * volatile tier (per call). The adapter sends the prefix as the system prompt and the two other
 * tiers as the user turn, in that order, so the cacheable bytes come first.
 */
public record Prompt(String staticPrefix, String slowTier, String volatileTier) {

    public static final Prompt EMPTY = new Prompt("", "", "");

    /** The user turn: slow tier, then volatile tier. */
    public String userText() {
        return slowTier.isEmpty() ? volatileTier : slowTier + "\n\n" + volatileTier;
    }

    /** A rough token count at four characters per token (docs/architecture.md §5.6.2 sizes). */
    public int estimatedTokens() {
        return TokenEstimate.of(staticPrefix) + TokenEstimate.of(slowTier) + TokenEstimate.of(volatileTier);
    }
}
