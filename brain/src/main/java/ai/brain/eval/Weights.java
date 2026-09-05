package ai.brain.eval;

/**
 * The evaluator's weight vector (docs/architecture.md §5.7). One instance per faction and tier
 * lives in data; the defaults here are the untuned starting point the arena tunes from.
 */
public record Weights(
        double conquestPoints,
        double conquestIncome,
        double workers,
        double resourceCapacity,
        double bases,
        double army,
        double garrison,
        double exposedArea,
        double development,
        double handQuality,
        double objective,
        double paranoia) {

    public static final Weights DEFAULT = new Weights(
            3.0, 4.0, 0.6, 0.4, 5.0, 1.0, 0.8, 3.0, 1.5, 0.3, 6.0, 0.5);
}
