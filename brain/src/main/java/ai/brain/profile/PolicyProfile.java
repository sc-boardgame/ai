package ai.brain.profile;

import ai.brain.seat.DecisionRng;
import engine.catalog.Faction;
import java.util.List;
import java.util.Optional;

/**
 * A seat's behaviour as data (docs/architecture.md D9, §5.8). Never changes legality; changes what
 * the seat wants. {@code temperature} values are softmax temperatures over candidate scores per
 * decision family (0 = argmax).
 */
public record PolicyProfile(
        Doctrine doctrine, Temperament temperament, Temperatures temperature,
        Optional<Faction> faction, List<String> techPath) {

    public record Temperatures(double tactical, double strategic, double cards) {
    }

    public PolicyProfile {
        techPath = List.copyOf(techPath);
    }

    public PolicyProfile(Doctrine doctrine, Temperament temperament, Temperatures temperature) {
        this(doctrine, temperament, temperature, Optional.empty(), List.of());
    }

    /** The same profile pinned to a faction at setup (when it is still free) and a technology path to buy first. */
    public PolicyProfile withFactionAndTechPath(Faction faction, List<String> techPath) {
        return new PolicyProfile(doctrine, temperament, temperature, Optional.of(faction), techPath);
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
        return new PolicyProfile(next, temperament, temperature, faction, techPath);
    }
}
