package ai.sim;

import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Bot;
import ai.brain.seat.DecisionRng;
import ai.tactician.TacticalBot;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.util.Optional;

/** Builds {@link TacticalBot}s (the Medium tier) with a fixed or per-game sampled profile. */
public final class TacticalFactory implements Arena.BotFactory {

    private final String name;
    private final Optional<PolicyProfile> profile;
    private final TacticalBot.Budget budget;

    private TacticalFactory(String name, Optional<PolicyProfile> profile, TacticalBot.Budget budget) {
        this.name = name;
        this.profile = profile;
        this.budget = budget;
    }

    public static TacticalFactory standard() {
        return new TacticalFactory("tactical", Optional.of(PolicyProfile.DEFAULT), TacticalBot.Budget.MEDIUM);
    }

    public static TacticalFactory withBudget(String name, PolicyProfile profile, TacticalBot.Budget budget) {
        return new TacticalFactory(name, Optional.of(profile), budget);
    }

    public static TacticalFactory randomProfile(TacticalBot.Budget budget) {
        return new TacticalFactory("tactical", Optional.empty(), budget);
    }

    @Override
    public Bot create(PlayerId seat, Catalog catalog, long seed) {
        PolicyProfile p = profile.orElseGet(() -> PolicyProfile.random(DecisionRng.of(seed, seat, -1)));
        return new TacticalBot(seat, catalog, p, seed, budget);
    }

    @Override
    public String name() {
        return name;
    }
}
