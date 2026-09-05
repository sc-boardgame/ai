package ai.brain.reflex;

import ai.brain.seat.Decision;
import java.util.Optional;

/**
 * One rule-based provider in a cluster's chain (docs/architecture.md §5.3): returns a decision or
 * empty to let the next provider try. Pure in the {@link Situation}.
 */
public interface Policy {

    Optional<Decision> decide(Situation s);
}
