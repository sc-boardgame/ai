package ai.app;

import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Bot;
import ai.strategist.client.HttpStrategistClient;
import ai.strategist.hard.HardSeat;
import ai.strategist.plan.ThinkingClock;
import ai.tactician.TacticalBot;
import engine.catalog.CatalogFixtures;
import engine.state.PlayerId;
import java.net.URI;
import java.util.Map;

/**
 * Wires the Hard tier for the brain container (docs/architecture.md §7.2): a {@link TacticalBot}
 * under a {@link HardSeat} talking to the strategist sidecar over HTTP. Environment:
 * {@code SC_STRATEGIST_URL} (default {@code http://localhost:8090}), {@code SC_THINKING}
 * ({@code fast} | {@code normal} | {@code deliberate}, the §5.11 thinking clock), {@code SC_GAME_ID}
 * (the key recordings and metering use; default the seat).
 */
public final class HardTier {

    private HardTier() {
    }

    public static Bot bot(PlayerId seat, PolicyProfile profile, long seed, Map<String, String> env) {
        URI url = URI.create(env.getOrDefault("SC_STRATEGIST_URL", "http://localhost:8090"));
        String gameId = env.getOrDefault("SC_GAME_ID", seat.leader());
        return new HardSeat(seat, CatalogFixtures.m1Stub(), profile, new HttpStrategistClient(url), gameId,
                ThinkingClock.named(env.get("SC_THINKING")),
                planner -> new TacticalBot(seat, CatalogFixtures.m1Stub(), profile, seed, planner, TacticalBot.Budget.HARD));
    }
}
