package ai.brain.seat;

import engine.state.PlayerId;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The only source of randomness inside a decision. Seeded from {@code (gameSeed, seat, seq)} so a
 * replay of the same inputs reproduces the same choices (docs/architecture.md D6, §5.9).
 */
public final class DecisionRng {

    private final SplittableRandom random;

    private DecisionRng(long seed) {
        this.random = new SplittableRandom(seed);
    }

    public static DecisionRng of(long gameSeed, PlayerId seat, long seq) {
        long h = gameSeed * 0x9E3779B97F4A7C15L;
        h ^= seat.leader().hashCode() * 0xC2B2AE3D27D4EB4FL;
        h ^= seq * 0x165667B19E3779F9L;
        return new DecisionRng(h);
    }

    /** A uniform double in {@code [0, 1)}. */
    public double next() {
        return random.nextDouble();
    }

    /** A uniform int in {@code [0, bound)}. */
    public int nextInt(int bound) {
        return random.nextInt(bound);
    }

    /** A uniform pick from a non-empty list. */
    public <T> T pick(List<T> items) {
        if (items.isEmpty()) {
            throw new IllegalArgumentException("cannot pick from an empty list");
        }
        return items.get(random.nextInt(items.size()));
    }
}
