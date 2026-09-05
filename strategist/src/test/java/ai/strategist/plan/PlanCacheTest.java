package ai.strategist.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Plan;
import ai.api.RoundPlan;
import ai.api.Usage;
import ai.strategist.fixtures.Reports;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanCacheTest {

    private static Plan plan(long seq, int round, CallKind kind, List<Assumptions.Placement> faceDown) {
        return new Plan("player1", seq, kind, new Assumptions(seq, round, "CP_RACE", "h", faceDown), Reports.roundPlan(),
                Usage.NONE, "");
    }

    @Test
    void newestPlanWhoseAssumptionsHoldWinsAndUsesAreTracked() {
        PlanCache cache = new PlanCache();
        Assumptions.Placement build = new Assumptions.Placement(RoundPlan.OrderKind.BUILD, "tarsonis");
        cache.store(plan(10, 2, CallKind.DRAFT, List.of()));
        cache.store(plan(12, 2, CallKind.DEEP, List.of()));
        cache.store(plan(20, 2, CallKind.DRAFT, List.of(build)));

        Assumptions beforePlacing = new Assumptions(15, 2, "CP_RACE", "h", List.of());
        PlanCache.Version v = cache.current(beforePlacing, List.of()).orElseThrow();
        assertEquals(2, v.version(), "the plan assuming our Build is face-down does not hold before we placed it");
        cache.markUsed(v.version(), 15);

        Assumptions afterPlacing = new Assumptions(21, 2, "CP_RACE", "h", List.of(build));
        assertEquals(3, cache.current(afterPlacing, List.of()).orElseThrow().version());

        Assumptions nextRound = new Assumptions(40, 3, "CP_RACE", "h", List.of());
        assertTrue(cache.current(nextRound, List.of()).isEmpty(), "nothing holds next round");
        assertEquals(3, cache.latest().orElseThrow().version());
        assertEquals(List.of(15L), cache.versions().get(1).usedBy());
        assertTrue(cache.versions().get(1).everUsed() && !cache.versions().get(0).everUsed());
        assertEquals(12, cache.byKey("player1", 12, CallKind.DEEP).orElseThrow().basedOnSeq());
        assertTrue(cache.byKey("player1", 12, CallKind.DRAFT).isEmpty());
    }

    @Test
    void thinkingClockBudgetsPerRoundAndPerGame() {
        ThinkingClock clock = new ThinkingClock(Duration.ofSeconds(60), Duration.ofSeconds(100));
        assertEquals(Duration.ofSeconds(60), clock.remaining(1));
        clock.spend(1, Duration.ofSeconds(50));
        assertEquals(Duration.ofSeconds(10), clock.remaining(1));
        assertEquals(Duration.ofSeconds(50), clock.remaining(2), "the game budget caps the next round");
        clock.spend(2, Duration.ofSeconds(70));
        assertEquals(Duration.ZERO, clock.remaining(2));
        assertEquals(Duration.ZERO, clock.remaining(3));
        assertEquals(Duration.ofSeconds(120), clock.spentInGame());
        assertEquals(Duration.ofSeconds(15), ThinkingClock.named("fast").remaining(1));
        assertEquals(Duration.ofSeconds(60), ThinkingClock.named(null).remaining(1));
    }
}
