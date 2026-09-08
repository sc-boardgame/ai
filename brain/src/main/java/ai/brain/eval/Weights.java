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
        double territory,
        double bases,
        double army,
        double garrison,
        double exposedArea,
        double development,
        double handQuality,
        double objective,
        double paranoia) {

    /** The untuned starting point. */
    public static final Weights DEFAULT = new Weights(
            3.0, 4.0, 0.6, 0.4, 0.5, 5.0, 1.0, 0.8, 3.0, 1.5, 0.3, 6.0, 0.5);

    private static final String RESOURCE = "/ai/brain/eval/weights.json";

    /** The tuned weights bundled with the brain ({@code ai/brain/eval/weights.json}), or {@link #DEFAULT}. */
    public static Weights bundled() {
        try (java.io.InputStream in = Weights.class.getResourceAsStream(RESOURCE)) {
            return in == null ? DEFAULT : fromJson(new com.fasterxml.jackson.databind.ObjectMapper().readTree(in));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    public static Weights fromJson(com.fasterxml.jackson.databind.JsonNode n) {
        return new Weights(n.get("conquestPoints").asDouble(), n.get("conquestIncome").asDouble(), n.get("workers").asDouble(),
                n.get("resourceCapacity").asDouble(), n.path("territory").asDouble(DEFAULT.territory()), n.get("bases").asDouble(),
                n.get("army").asDouble(), n.get("garrison").asDouble(),
                n.get("exposedArea").asDouble(), n.get("development").asDouble(), n.get("handQuality").asDouble(),
                n.get("objective").asDouble(), n.get("paranoia").asDouble());
    }

    public String toJson() {
        return String.format(java.util.Locale.ROOT,
                "{\"conquestPoints\": %.3f, \"conquestIncome\": %.3f, \"workers\": %.3f, \"resourceCapacity\": %.3f, "
                        + "\"territory\": %.3f, \"bases\": %.3f, \"army\": %.3f, \"garrison\": %.3f, \"exposedArea\": %.3f, "
                        + "\"development\": %.3f, \"handQuality\": %.3f, \"objective\": %.3f, \"paranoia\": %.3f}",
                conquestPoints, conquestIncome, workers, resourceCapacity, territory, bases, army, garrison, exposedArea,
                development, handQuality, objective, paranoia);
    }

    /** The weight vector as an array in declaration order, for tuners. */
    public double[] toArray() {
        return new double[] {conquestPoints, conquestIncome, workers, resourceCapacity, territory, bases, army, garrison,
                exposedArea, development, handQuality, objective, paranoia};
    }

    public static Weights fromArray(double[] a) {
        return new Weights(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], a[10], a[11], a[12]);
    }
}
