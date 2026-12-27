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
    void aPlanWithoutOrdersIsRejected() {
        assertEquals(List.of("orders: the plan has none"), PlanValidator.validate(RoundPlan.empty(), REPORT));
    }

    @Test
    void unknownPlanetInAnOrderIsRejected() {
        assertEquals(List.of("order 1 (BUILD korhal): unknown planet"), PlanValidator.validate(only(build("korhal")), REPORT));
    }

    @Test
    void orderOnAPlanetWhereWeMayNotPlaceIsRejected() {
        List<String> problems = PlanValidator.validate(only(build("pridewater")), REPORT);
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("PLAN-BG-040"), problems.toString());
    }

    /** The planet of a token of ours may have become one where no more may be placed. */
    @Test
    void ordersOnTheBoardMayLieAnywhere() {
        SituationReport.Universe u = REPORT.universe();
        SituationReport later = new SituationReport(REPORT.gameId(), REPORT.seat(), REPORT.seq(), CallKind.REVISE, REPORT.priority(),
                REPORT.deadlineMs(), REPORT.faction(), REPORT.broodWar(), REPORT.phase(), REPORT.board(), REPORT.panels(), REPORT.hand(),
                REPORT.eventCardsHeld(), REPORT.beliefs(), REPORT.candidates(), REPORT.profile(), REPORT.lastPlan(), REPORT.budget(),
                REPORT.delta(), REPORT.question(), new SituationReport.Universe(u.planets(), u.players(), u.opponents(), u.round(), 2), REPORT.assumptions());
        assertEquals(List.of(), PlanValidator.validate(only(build("pridewater")), later));
    }

    @Test
    void picksAreNumbersOfOptions() {
        SituationReport.Question q = new SituationReport.Question("", List.of("a", "b", "c"), 2);
        assertEquals(List.of(), PlanValidator.validate(new Choice("", List.of(3, 3)), q));
        assertEquals(List.of("picks: none"), PlanValidator.validate(new Choice("", List.of()), q));
        assertEquals(List.of("picks: 3, at most 2 may be taken", "picks: there is no option 0", "picks: there is no option 4"),
                PlanValidator.validate(new Choice("", List.of(0, 1, 4)), q));
    }

    @Test
    void aMobilizeMustSayWhatMovesWhere() {
        assertEquals(List.of(), PlanValidator.validate(only(mobilize()), REPORT), "no moves: a reserve");
        assertEquals(List.of(
                        "order 1 (MOBILIZE chau-sara): zerg_zergling has count 0",
                        "order 1 (MOBILIZE chau-sara): chau-sara has no area 2",
                        "order 1 (MOBILIZE chau-sara): unknown planet mars",
                        "order 1 (MOBILIZE chau-sara): tarsonis has no area 7",
                        "order 1 (MOBILIZE chau-sara): chau-sara has no area -1"),
                PlanValidator.validate(only(mobilize(
                        new RoundPlan.Move("zerg_zergling", 0, "tarsonis", 0, 2),
                        new RoundPlan.Move("zerg_zergling", 1, "mars", 0, 1),
                        new RoundPlan.Move("zerg_zergling", 1, "tarsonis", 7, 1),
                        new RoundPlan.Move("zerg_zergling", 1, "tarsonis", 0, RoundPlan.ANY_AREA))), REPORT));
    }

    @Test
    void aDefendGuardsOneArea() {
        RoundPlan.Move nobody = new RoundPlan.Move("any", 0, "", RoundPlan.ANY_AREA, 1);
        assertEquals(List.of(), PlanValidator.validate(only(defend(nobody)), REPORT));
        assertEquals(1, PlanValidator.validate(only(defend()), REPORT).size());
        assertEquals(1, PlanValidator.validate(only(defend(nobody, new RoundPlan.Move("any", 1, "", RoundPlan.ANY_AREA, 0))), REPORT).size());
        assertEquals(List.of("orders: only one Defend may be used in a round (DEF-BW-050)"),
                PlanValidator.validate(new RoundPlan("", List.of(defend(nobody), defend(nobody)), ""), REPORT));
    }

    private static RoundPlan.Order defend(RoundPlan.Move... moves) {
        return new RoundPlan.Order(RoundPlan.OrderKind.DEFEND, "chau-sara", "", List.of(moves), List.of());
    }

    @Test
    void purchasesNameKnownPlaces() {
        assertEquals(List.of(
                        "order 1 (BUILD tarsonis): tarsonis has no area 3",
                        "order 1 (BUILD tarsonis): a transport needs toPlanet, a planet id"),
                PlanValidator.validate(only(build("tarsonis",
                        new RoundPlan.Buy("zerg_zergling", 1, 3, ""),
                        new RoundPlan.Buy("transport", 1, RoundPlan.ANY_AREA, ""),
                        new RoundPlan.Buy("worker", 1, RoundPlan.ANY_AREA, ""))), REPORT));
        assertFalse(PlanValidator.isValid(only(build("mars")), REPORT));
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

    private static RoundPlan only(RoundPlan.Order order) {
        return new RoundPlan("", List.of(order), "");
    }

    private static RoundPlan.Order build(String planet, RoundPlan.Buy... buys) {
        return new RoundPlan.Order(RoundPlan.OrderKind.BUILD, planet, "", List.of(), List.of(buys));
    }

    private static RoundPlan.Order mobilize(RoundPlan.Move... moves) {
        return new RoundPlan.Order(RoundPlan.OrderKind.MOBILIZE, "chau-sara", "", List.of(moves), List.of());
    }
}
