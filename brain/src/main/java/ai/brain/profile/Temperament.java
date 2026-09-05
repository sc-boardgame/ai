package ai.brain.profile;

/**
 * How a doctrine is executed (docs/architecture.md §5.8): the attack-acceptance margin (how many
 * units beyond parity a reflex attack needs), how much of a base planet's army may leave, and
 * whether a weak revealed order is converted to an Event card.
 */
public enum Temperament {
    AGGRESSIVE(0, 1, 0.2),
    BALANCED(1, 1, 0.4),
    DEFENSIVE(2, 2, 0.6),
    OPPORTUNISTIC(1, 1, 0.3);

    private final int attackMargin;
    private final int minGarrison;
    private final double eventCardPreference;

    Temperament(int attackMargin, int minGarrison, double eventCardPreference) {
        this.attackMargin = attackMargin;
        this.minGarrison = minGarrison;
        this.eventCardPreference = eventCardPreference;
    }

    /** Units beyond the defender's count a reflex attack requires. */
    public int attackMargin() {
        return attackMargin;
    }

    /** Units that stay in a base area when the rest mobilize away. */
    public int minGarrison() {
        return minGarrison;
    }

    /** Weight of taking the Event-card option over a low-value revealed order. */
    public double eventCardPreference() {
        return eventCardPreference;
    }
}
