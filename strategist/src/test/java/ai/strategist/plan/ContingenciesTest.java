package ai.strategist.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Contingency;
import ai.api.Directive;
import ai.api.RoundPlan;
import ai.api.Trigger;
import ai.api.TriggerKind;
import ai.strategist.fixtures.Reports;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Every trigger kind of the vocabulary evaluates as a pure function over the facts. */
class ContingenciesTest {

    private static final Facts FACTS = new Facts(2, 3, Set.of("tarsonis"),
            List.of(new Facts.Revealed("player2", "MOBILIZE", "chau-sara"), new Facts.Revealed("player1", "BUILD", "tarsonis")),
            Set.of("pridewater"), Set.of("chau-sara"), Set.of("tarsonis"), 4, 1, 2);

    @Test
    void everyTriggerKind() {
        assertTrue(Contingencies.fires(Trigger.onPlanet(TriggerKind.ENEMY_ORDER_PLACED_ON_PLANET, "tarsonis"), FACTS));
        assertFalse(Contingencies.fires(Trigger.onPlanet(TriggerKind.ENEMY_ORDER_PLACED_ON_PLANET, "chau-sara"), FACTS));
        assertTrue(Contingencies.fires(Trigger.onPlanet(TriggerKind.ORDER_REVEALED_ON_PLANET, "chau-sara"), FACTS));
        assertTrue(Contingencies.fires(new Trigger(TriggerKind.ORDER_REVEALED_ON_PLANET, "chau-sara", "player2", 0), FACTS));
        assertFalse(Contingencies.fires(new Trigger(TriggerKind.ORDER_REVEALED_ON_PLANET, "chau-sara", "player1", 0), FACTS));
        assertTrue(Contingencies.fires(Trigger.onPlanet(TriggerKind.BASE_LOST, ""), FACTS));
        assertTrue(Contingencies.fires(Trigger.onPlanet(TriggerKind.BASE_LOST, "pridewater"), FACTS));
        assertFalse(Contingencies.fires(Trigger.onPlanet(TriggerKind.BASE_LOST, "tarsonis"), FACTS));
        assertTrue(Contingencies.fires(Trigger.onPlanet(TriggerKind.BATTLE_LOST, "chau-sara"), FACTS));
        assertTrue(Contingencies.fires(Trigger.onPlanet(TriggerKind.BATTLE_WON, "tarsonis"), FACTS));
        assertFalse(Contingencies.fires(Trigger.onPlanet(TriggerKind.BATTLE_WON, "chau-sara"), FACTS));
        assertTrue(Contingencies.fires(Trigger.atLeast(TriggerKind.CP_DELTA, 4), FACTS));
        assertFalse(Contingencies.fires(Trigger.atLeast(TriggerKind.CP_DELTA, 5), FACTS));
        assertTrue(Contingencies.fires(Trigger.atLeast(TriggerKind.END_DRAWS_NEAR_COUNT, 1), FACTS));
        assertFalse(Contingencies.fires(Trigger.atLeast(TriggerKind.END_DRAWS_NEAR_COUNT, 2), FACTS));
        assertTrue(Contingencies.fires(Trigger.atLeast(TriggerKind.STAGE_REACHED, 2), FACTS));
        assertFalse(Contingencies.fires(Trigger.atLeast(TriggerKind.STAGE_REACHED, 3), FACTS));
        Facts quiet = Facts.quiet(2, 1);
        for (TriggerKind k : TriggerKind.values()) {
            // Stage I is where a quiet game starts, so the stage trigger is asked for Stage II.
            assertFalse(Contingencies.fires(new Trigger(k, "tarsonis", "", k == TriggerKind.STAGE_REACHED ? 2 : 1), quiet), k.name());
        }
    }

    @Test
    void matchingKeepsPlanOrderAndCoversAskAboutThePlanet() {
        RoundPlan base = Reports.roundPlan();
        Contingency edn = new Contingency(Trigger.atLeast(TriggerKind.END_DRAWS_NEAR_COUNT, 1), Directive.play("CLAIM_AREAS", "chau-sara", ""));
        Contingency never = new Contingency(Trigger.atLeast(TriggerKind.CP_DELTA, 9), Directive.order("BUILD", "tarsonis", ""));
        RoundPlan plan = new RoundPlan(base.plays(), base.orders(), base.buildPriorities(), base.researchPriorities(),
                base.aggression(), base.holdAreas(), base.targetAreas(), base.postures(), base.retreatPolicy(),
                List.of(never, base.contingencies().get(0), edn), base.notes());
        List<Contingency> matched = Contingencies.matching(plan, FACTS);
        assertEquals(List.of(base.contingencies().get(0), edn), matched);
        assertTrue(Contingencies.covers(plan, "tarsonis", FACTS), "the enemy token on tarsonis is answered");
        assertTrue(Contingencies.covers(plan, "chau-sara", FACTS), "the End-Draws-Near directive targets chau-sara");
        assertFalse(Contingencies.covers(plan, "pridewater", FACTS));
    }
}
