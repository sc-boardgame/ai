package ai.brain.profile;

import ai.brain.seat.DecisionRng;
import java.util.List;

/**
 * A seat's behaviour as data (docs/architecture.md D9, §5.8). Never changes legality; changes what
 * the seat wants. {@code temperature} values are softmax temperatures over candidate scores per
 * decision family (0 = argmax).
 */
public record PolicyProfile(Doctrine doctrine, Temperament temperament, Temperatures temperature) {

    public record Temperatures(double tactical, double strategic, double cards) {
    }

    public static final PolicyProfile DEFAULT =
            new PolicyProfile(Doctrine.CP_RACE, Temperament.BALANCED, new Temperatures(0.15, 0.3, 0.5));

    /** The Easy tier: hot temperatures, so every decision is noticeably random. */
    public static final PolicyProfile EASY =
            new PolicyProfile(Doctrine.CP_RACE, Temperament.BALANCED, new Temperatures(1.0, 1.0, 1.0));

    /** A profile sampled uniformly over doctrines and temperaments. */
    public static PolicyProfile random(DecisionRng rng) {
        return new PolicyProfile(
                rng.pick(List.of(Doctrine.values())),
                rng.pick(List.of(Temperament.values())),
                DEFAULT.temperature());
    }

    public PolicyProfile withDoctrine(Doctrine next) {
        return new PolicyProfile(next, temperament, temperature);
    }
}
