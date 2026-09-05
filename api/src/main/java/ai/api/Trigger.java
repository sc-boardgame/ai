package ai.api;

/**
 * One contingency trigger: a {@link TriggerKind} plus the arguments it reads. Unused arguments are
 * the empty string or zero, so the record stays a fixed shape the model's output schema can express
 * (no optional keys, {@code additionalProperties: false}).
 */
public record Trigger(TriggerKind kind, String planet, String player, int value) {

    public Trigger {
        planet = planet == null ? "" : planet;
        player = player == null ? "" : player;
    }

    public static Trigger onPlanet(TriggerKind kind, String planet) {
        return new Trigger(kind, planet, "", 0);
    }

    public static Trigger atLeast(TriggerKind kind, int value) {
        return new Trigger(kind, "", "", value);
    }
}
