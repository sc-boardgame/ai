package ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** S1 done-when: invalid plans are rejected with a reason. */
class PlanValidatorTest {

    private static final SituationReport REPORT = Fixtures.report();

    @Test
    void theFixturePlanIsValid() {
        assertEquals(List.of(), PlanValidator.validate(Fixtures.plan(), REPORT));
    }

    @Test
    void unknownPlanetInAnOrderIsRejected() {
        RoundPlan p = with(Fixtures.plan(), List.of(
                new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, "korhal", "", RoundPlan.StackPreference.ANY)));
        List<String> problems = PlanValidator.validate(p, REPORT);
        assertEquals(List.of("orders.BUILD: unknown planet korhal"), problems);
    }

    @Test
    void orderOnAPlanetWhereWeMayNotPlaceIsRejected() {
        RoundPlan p = with(Fixtures.plan(), List.of(
                new RoundPlan.OrderIntent(RoundPlan.OrderKind.MOBILIZE, "pridewater", "", RoundPlan.StackPreference.ANY)));
        List<String> problems = PlanValidator.validate(p, REPORT);
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("PLAN-BG-040"), problems.toString());
    }

    @Test
    void unknownPlayIsRejected() {
        RoundPlan base = Fixtures.plan();
        RoundPlan p = new RoundPlan(List.of(new RoundPlan.PlayChoice("NUKE_EVERYTHING", "tarsonis", "", 1)), base.orders(),
                base.buildPriorities(), base.researchPriorities(), base.aggression(), base.holdAreas(), base.targetAreas(),
                base.postures(), base.retreatPolicy(), base.contingencies(), base.notes());
        assertEquals(List.of("plays: unknown play NUKE_EVERYTHING"), PlanValidator.validate(p, REPORT));
    }

    @Test
    void areaIndexOutOfRangeIsRejected() {
        RoundPlan base = Fixtures.plan();
        RoundPlan p = new RoundPlan(base.plays(), base.orders(), base.buildPriorities(), base.researchPriorities(),
                base.aggression(), List.of(new RoundPlan.AreaRef("chau-sara", 2)), base.targetAreas(),
                List.of(new RoundPlan.Posture("tarsonis", RoundPlan.PostureKind.CLAIM, List.of(0, 7))),
                base.retreatPolicy(), base.contingencies(), base.notes());
        List<String> problems = PlanValidator.validate(p, REPORT);
        assertEquals(List.of("holdAreas: chau-sara has no area 2", "postures[tarsonis].mustHold: tarsonis has no area 7"), problems);
    }

    @Test
    void malformedContingenciesAreRejected() {
        RoundPlan base = Fixtures.plan();
        List<Contingency> bad = List.of(
                new Contingency(new Trigger(TriggerKind.ENEMY_ORDER_PLACED_ON_PLANET, "", "", 0), Directive.order("BUILD", "tarsonis", "")),
                new Contingency(new Trigger(TriggerKind.ORDER_REVEALED_ON_PLANET, "tarsonis", "player9", 0), Directive.order("BUILD", "tarsonis", "")),
                new Contingency(Trigger.atLeast(TriggerKind.CP_DELTA, 0), new Directive("", "", "", "", "")),
                new Contingency(Trigger.atLeast(TriggerKind.STAGE_REACHED, 4), Directive.order("NUKE", "tarsonis", "")),
                new Contingency(Trigger.atLeast(TriggerKind.END_DRAWS_NEAR_COUNT, 1), Directive.order("BUILD", "", "")),
                new Contingency(Trigger.onPlanet(TriggerKind.BATTLE_LOST, "mars"), Directive.play("ASSAULT", "venus", "")));
        RoundPlan p = new RoundPlan(base.plays(), base.orders(), base.buildPriorities(), base.researchPriorities(),
                base.aggression(), base.holdAreas(), base.targetAreas(), base.postures(), base.retreatPolicy(), bad, base.notes());
        List<String> problems = PlanValidator.validate(p, REPORT);
        assertTrue(problems.contains("contingencies: ENEMY_ORDER_PLACED_ON_PLANET needs a planet"), problems.toString());
        assertTrue(problems.contains("contingencies: unknown player player9"), problems.toString());
        assertTrue(problems.contains("contingencies: CP_DELTA needs a positive value"), problems.toString());
        assertTrue(problems.contains("contingencies.then: empty directive"), problems.toString());
        assertTrue(problems.contains("contingencies: STAGE_REACHED needs a stage 1-3"), problems.toString());
        assertTrue(problems.contains("contingencies.then: unknown order type NUKE"), problems.toString());
        assertTrue(problems.contains("contingencies.then: an order needs a planet"), problems.toString());
        assertTrue(problems.contains("contingencies.BATTLE_LOST: unknown planet mars"), problems.toString());
        assertTrue(problems.contains("contingencies.then.target: unknown planet venus"), problems.toString());
        assertFalse(PlanValidator.isValid(p, REPORT));
    }

    @Test
    void assumptionsHoldAcrossOurOwnPlacementsAndReveals() {
        Assumptions.Placement build = new Assumptions.Placement(RoundPlan.OrderKind.BUILD, "tarsonis");
        Assumptions.Placement mob = new Assumptions.Placement(RoundPlan.OrderKind.MOBILIZE, "chau-sara");
        Assumptions planned = new Assumptions(10, 2, "CP_RACE", "h", List.of(build));
        assertTrue(planned.holdFor(new Assumptions(12, 2, "CP_RACE", "h", List.of(build, mob)), List.of()));
        assertTrue(planned.holdFor(new Assumptions(30, 2, "CP_RACE", "h", List.of(mob)), List.of(build)), "revealed by us");
        assertFalse(planned.holdFor(new Assumptions(12, 3, "CP_RACE", "h", List.of(build)), List.of()), "next round");
        assertFalse(planned.holdFor(new Assumptions(12, 2, "TURTLE", "h", List.of(build)), List.of()), "doctrine switched");
        assertFalse(planned.holdFor(new Assumptions(12, 2, "CP_RACE", "h2", List.of(build)), List.of()), "board changed");
        assertFalse(planned.holdFor(new Assumptions(12, 2, "CP_RACE", "h", List.of(mob)), List.of()), "we deviated");
    }

    private static RoundPlan with(RoundPlan base, List<RoundPlan.OrderIntent> orders) {
        return new RoundPlan(base.plays(), orders, base.buildPriorities(), base.researchPriorities(), base.aggression(),
                base.holdAreas(), base.targetAreas(), base.postures(), base.retreatPolicy(), base.contingencies(), base.notes());
    }
}
