package ai.sim;

import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.DecisionRng;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.util.Optional;

/** Builds {@link ReflexBot}s with a fixed profile, or one sampled per game and seat. */
public final class ReflexFactory implements Arena.BotFactory {

    private final String name;
    private final Optional<PolicyProfile> profile;

    private ReflexFactory(String name, Optional<PolicyProfile> profile) {
        this.name = name;
        this.profile = profile;
    }

    public static ReflexFactory withProfile(String name, PolicyProfile profile) {
        return new ReflexFactory(name, Optional.of(profile));
    }

    /** Doctrine and temperament sampled from the seed per seat (docs/architecture.md §5.8). */
    public static ReflexFactory randomProfile() {
        return new ReflexFactory("reflex", Optional.empty());
    }

    public static ReflexFactory standard() {
        return withProfile("reflex", PolicyProfile.DEFAULT);
    }

    @Override
    public Bot create(PlayerId seat, Catalog catalog, long seed) {
        PolicyProfile p = profile.orElseGet(() -> PolicyProfile.random(DecisionRng.of(seed, seat, -1)));
        return new ReflexBot(seat, catalog, p, seed, new ai.playbook.PlaybookOrderPlanner());
    }

    @Override
    public String name() {
        return name;
    }
}
