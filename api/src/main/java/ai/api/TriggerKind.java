package ai.api;

/**
 * The fixed contingency-trigger vocabulary (docs/architecture.md §5.10): every kind can be
 * evaluated on the redacted view by the brain, so a contingency answers a surprise without another
 * strategist call. The fields of {@link Trigger} each kind reads are listed per constant.
 */
public enum TriggerKind {
    /** An order (anyone's, or {@code player}'s if given) was revealed on {@code planet} this round. */
    ORDER_REVEALED_ON_PLANET,
    /** An enemy token is present in {@code planet}'s order stack ({@code PLAN-BG-050}). */
    ENEMY_ORDER_PLACED_ON_PLANET,
    /** One of our bases was lost (on {@code planet} if given) since the plan was made. */
    BASE_LOST,
    /** A battle we fought (on {@code planet} if given) ended with our side losing. */
    BATTLE_LOST,
    /** A battle we fought (on {@code planet} if given) ended with our side winning. */
    BATTLE_WON,
    /** The leading opponent's conquest points minus ours is at least {@code value}. */
    CP_DELTA,
    /** At least {@code value} "The End Draws Near" cards are in the common play area ({@code WIN-BG-070}). */
    END_DRAWS_NEAR_COUNT,
    /** The Event deck has reached stage {@code value} (1–3; {@code WIN-BG-060}). */
    STAGE_REACHED
}
