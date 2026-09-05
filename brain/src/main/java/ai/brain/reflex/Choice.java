package ai.brain.reflex;

import ai.brain.seat.Candidate;
import ai.brain.seat.DecisionRng;
import java.util.ArrayList;
import java.util.List;

/**
 * Chooses among scored candidates: argmax at temperature 0 (ties broken by the decision RNG so a
 * deterministic bot does not leak its hand), softmax over scores otherwise
 * (docs/architecture.md §5.8, randomization level 2).
 */
public final class Choice {

    private Choice() {
    }

    public static Candidate pick(List<Candidate> candidates, double temperature, DecisionRng rng) {
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException("no candidates");
        }
        if (temperature <= 0.0) {
            double best = Double.NEGATIVE_INFINITY;
            List<Candidate> ties = new ArrayList<>();
            for (Candidate c : candidates) {
                if (c.score() > best + 1e-9) {
                    best = c.score();
                    ties.clear();
                    ties.add(c);
                } else if (Math.abs(c.score() - best) <= 1e-9) {
                    ties.add(c);
                }
            }
            return rng.pick(ties);
        }
        double max = candidates.stream().mapToDouble(Candidate::score).max().orElse(0.0);
        double[] weights = new double[candidates.size()];
        double total = 0.0;
        for (int i = 0; i < candidates.size(); i++) {
            weights[i] = Math.exp((candidates.get(i).score() - max) / temperature);
            total += weights[i];
        }
        double r = rng.next() * total;
        for (int i = 0; i < candidates.size(); i++) {
            r -= weights[i];
            if (r <= 0.0) {
                return candidates.get(i);
            }
        }
        return candidates.get(candidates.size() - 1);
    }
}
