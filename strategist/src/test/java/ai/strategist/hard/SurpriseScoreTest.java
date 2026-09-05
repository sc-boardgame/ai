package ai.strategist.hard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Contingency;
import ai.api.Directive;
import ai.api.RoundPlan;
import ai.api.Trigger;
import ai.api.TriggerKind;
import ai.strategist.fixtures.Reports;
import ai.strategist.plan.Facts;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The §5.11 detectors as a pure function over snapshots; contingencies subtract. */
class SurpriseScoreTest {

    private static Snapshot snapshot(long seq, Set<String> enemyOrders, Set<String> covered, Map<String, Double> threat,
                                     Set<String> bases, Map<String, Integer> cp, int cards, int edn, int stage) {
        return new Snapshot(seq, 2, Map.of("tarsonis", 3, "chau-sara", 1), Map.of("tarsonis", 0, "chau-sara", 2, "pridewater", 2),
                threat, enemyOrders, covered, bases, cp, cards, edn, stage);
    }

    private static final Snapshot QUIET = snapshot(10, Set.of(), Set.of(), Map.of(), Set.of("tarsonis"),
            Map.of("player1", 3, "player2", 3), 2, 0, 1);

    @Test
    void anEnemyTokenOnOurHomePlanetIsAHighSurpriseUnlessAContingencyAnswersIt() {
        Snapshot now = snapshot(12, Set.of("tarsonis", "pridewater"), Set.of(), Map.of(), Set.of("tarsonis"),
                Map.of("player1", 3, "player2", 3), 2, 0, 1);
        Facts facts = FactsBuilder.facts(now, Optional.of(QUIET), ai.brain.seat.SeatMemory.fresh(new engine.state.PlayerId("player1")));
        SurpriseScore.Score s = SurpriseScore.score("player1", now, Optional.of(QUIET), facts, Optional.empty());
        assertEquals(3.0, s.total());
        assertEquals(WaitMode.DRAFT, WaitMode.of(s.total()));
        assertEquals("enemy order on held planet on tarsonis", s.delta());
        // pridewater is neither held nor planned: not a surprise.
        assertEquals(1, s.contributions().size());

        RoundPlan plan = Reports.roundPlan(); // carries "if an enemy token lands on tarsonis, Build there"
        SurpriseScore.Score answered = SurpriseScore.score("player1", now, Optional.of(QUIET), facts, Optional.of(plan));
        assertEquals(0.0, answered.total());
        assertEquals(1, answered.answered().size());
        assertEquals(WaitMode.ACT, WaitMode.of(answered.total()));
    }

    @Test
    void coveredPlacementNewReachLossesAndTempoAddUpAndAreCappedByTheModes() {
        Snapshot now = snapshot(12, Set.of("tarsonis"), Set.of("tarsonis"), Map.of("tarsonis", 5.0), Set.of(),
                Map.of("player1", 3, "player2", 7), 1, 1, 2);
        Facts facts = FactsBuilder.facts(now, Optional.of(QUIET), ai.brain.seat.SeatMemory.fresh(new engine.state.PlayerId("player1")));
        assertEquals(Set.of("tarsonis"), facts.basesLost());
        assertEquals(4, facts.cpDeltaVsLeader());
        SurpriseScore.Score s = SurpriseScore.score("player1", now, Optional.of(QUIET), facts, Optional.empty());
        List<SurpriseScore.Detector> detectors = s.contributions().stream().map(SurpriseScore.Contribution::detector).toList();
        assertEquals(List.of(SurpriseScore.Detector.ENEMY_ORDER_ON_HELD_PLANET, SurpriseScore.Detector.PLANNED_PLACEMENT_COVERED,
                SurpriseScore.Detector.NEW_REACH, SurpriseScore.Detector.LOSS_OUTSIDE_PLAN, SurpriseScore.Detector.LOSS_OUTSIDE_PLAN,
                SurpriseScore.Detector.TEMPO_SHIFT), detectors);
        assertEquals(12.5, s.total());
        assertEquals(WaitMode.DEEP, WaitMode.of(s.total()));
        // A plan whose End-Draws-Near contingency fires answers the tempo shift only.
        RoundPlan base = Reports.roundPlan();
        RoundPlan plan = new RoundPlan(base.plays(), base.orders(), base.buildPriorities(), base.researchPriorities(), base.aggression(),
                base.holdAreas(), base.targetAreas(), base.postures(), base.retreatPolicy(),
                List.of(new Contingency(Trigger.atLeast(TriggerKind.END_DRAWS_NEAR_COUNT, 1), Directive.play("CLAIM_AREAS", "chau-sara", ""))),
                base.notes());
        SurpriseScore.Score withPlan = SurpriseScore.score("player1", now, Optional.of(QUIET), facts, Optional.of(plan));
        assertEquals(11.0, withPlan.total());
    }

    @Test
    void ourOwnConquestJumpIsNotATempoSurpriseAndTheFirstViewHasNoDiff() {
        Snapshot now = snapshot(12, Set.of(), Set.of(), Map.of(), Set.of("tarsonis"), Map.of("player1", 8, "player2", 3), 2, 0, 1);
        Facts facts = Facts.quiet(2, 1);
        assertEquals(0.0, SurpriseScore.score("player1", now, Optional.of(QUIET), facts, Optional.empty()).total());
        assertEquals(1.5, SurpriseScore.score("player2", now, Optional.of(QUIET), facts, Optional.empty()).total());
        assertEquals(0.0, SurpriseScore.score("player1", now, Optional.empty(), facts, Optional.empty()).total());
        assertTrue(WaitMode.LOCAL.deadline().compareTo(WaitMode.DRAFT.deadline()) < 0);
        assertTrue(!WaitMode.LOCAL.waits() && WaitMode.DEEP.waits());
    }
}
