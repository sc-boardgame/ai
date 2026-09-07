package ai.strategist.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.fixtures.Reports;
import ai.strategist.fixtures.ScriptedStrategist;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** S4 done-when: scheduler tests with a scripted strategist and a fake clock. */
class SchedulerTest {

    /** A clock the test advances by hand. */
    static final class FakeClock extends Clock {
        long millis = 1_000_000;

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }
    }

    private final ScriptedStrategist strategist = new ScriptedStrategist();
    private final FakeClock clock = new FakeClock();
    private final Scheduler scheduler = new Scheduler(strategist, PlanRequest::of, clock, Scheduler.Limits.DEFAULT);

    private static SituationReport report(long seq, CallKind kind, Priority priority) {
        return Reports.report("player1", seq, kind).withPriority(priority, 8000);
    }

    @Test
    void singleFlightAndIdempotentOnSeatSeqAndKind() throws Exception {
        SituationReport r = report(10, CallKind.DEEP, Priority.BACKGROUND);
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(r));
        assertInstanceOf(Scheduler.Outcome.Duplicate.class, scheduler.submit(r));
        assertEquals(1, strategist.calls().size());
        assertTrue(scheduler.await("player1", 10, CallKind.DEEP, Duration.ofMillis(20)).isEmpty(), "204 while in flight");
        clock.millis += 3000;
        strategist.answerLast();
        Optional<Plan> plan = scheduler.await("player1", 10, CallKind.DEEP, Duration.ofSeconds(2));
        assertEquals(10, plan.orElseThrow().basedOnSeq());
        assertInstanceOf(Scheduler.Outcome.Duplicate.class, scheduler.submit(r), "answered situations stay idempotent");
        Scheduler.Stats s = scheduler.stats();
        assertEquals(1, s.planned());
        assertEquals(3000, s.latencyMsTotal());
        assertEquals(2, s.duplicates());
        assertEquals(Optional.of("planned"), scheduler.outcomeOf(r.key()));
        assertEquals(1, scheduler.cache("player1").size());
    }

    @Test
    void aNewerSituationOfTheSameKindCancelsTheOlderOne() throws Exception {
        scheduler.submit(report(10, CallKind.DRAFT, Priority.BACKGROUND));
        ScriptedStrategist.Call first = strategist.last();
        // The round's background draft budget is one; the newer draft is the urgent re-plan.
        scheduler.submit(report(12, CallKind.DRAFT, Priority.URGENT));
        assertTrue(first.future().isCancelled(), "older call cancelled");
        assertEquals(1, scheduler.stats().cancelled());
        assertTrue(scheduler.await("player1", 10, CallKind.DRAFT, Duration.ofSeconds(1)).isEmpty(), "a cancelled call ends the wait");
        strategist.answerLast();
        assertEquals(12, scheduler.await("player1", 12, CallKind.DRAFT, Duration.ofSeconds(1)).orElseThrow().basedOnSeq());
        // The cancelled call's late answer (if it came) is ignored: nothing stored under seq 10.
        first.future().obtrudeValue(new PlanResponse.Planned(Reports.plan(first.report(), Reports.roundPlan())));
        assertTrue(scheduler.cache("player1").byKey("player1", 10, CallKind.DRAFT).isEmpty());
    }

    @Test
    void urgentPreemptsBackgroundWorkOfTheSeatOnly() {
        scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND));
        ScriptedStrategist.Call deep = strategist.last();
        scheduler.submit(Reports.report("player2", 10, CallKind.DEEP));
        ScriptedStrategist.Call other = strategist.last();
        scheduler.submit(report(11, CallKind.DRAFT, Priority.URGENT));
        assertTrue(deep.future().isCancelled(), "the seat's background deep plan is pre-empted");
        assertTrue(!other.future().isCancelled(), "another seat's work is untouched");
        assertEquals(Optional.of("cancelled: pre-empted"), scheduler.outcomeOf(deep.report().key()));
    }

    @Test
    void invalidatedAssumptionsCancelTheCallInFlight() {
        scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND));
        ScriptedStrategist.Call deep = strategist.last();
        SituationReport base = report(11, CallKind.STANCE, Priority.BACKGROUND);
        SituationReport boardChanged = new SituationReport(base.gameId(), base.seat(), base.seq(), base.callKind(), base.priority(),
                base.deadlineMs(), base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), base.lastPlan(), base.memo(), base.deviations(),
                base.budget(), base.delta(), base.universe(), new Assumptions(11, 2, "CP_RACE", "h2", List.of()));
        scheduler.submit(boardChanged);
        assertTrue(deep.future().isCancelled());
        assertEquals(Optional.of("cancelled: invalidated"), scheduler.outcomeOf(deep.report().key()));
    }

    @Test
    void aReflectionInFlightSurvivesTheNextRoundsPlanAndAnUrgentCall() {
        scheduler.submit(report(10, CallKind.REFLECTION, Priority.BACKGROUND));
        ScriptedStrategist.Call reflection = strategist.last();
        SituationReport base = report(11, CallKind.DRAFT, Priority.BACKGROUND);
        SituationReport nextRound = new SituationReport(base.gameId(), base.seat(), base.seq(), base.callKind(), base.priority(),
                base.deadlineMs(), base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), base.lastPlan(), base.memo(), base.deviations(),
                base.budget(), base.delta(), base.universe(), new Assumptions(11, 3, "CP_RACE", "h3", List.of()));
        scheduler.submit(nextRound);
        scheduler.submit(report(12, CallKind.DEEP, Priority.URGENT));
        assertFalse(reflection.future().isCancelled(), "a reflection looks back at a finished round: nothing invalidates it");
        assertTrue(scheduler.inFlight(reflection.report().key()));
        reflection.future().complete(new ai.strategist.PlanResponse.Planned(Reports.plan(reflection.report(), RoundPlan.empty())));
        assertEquals(Optional.of("planned"), scheduler.outcomeOf(reflection.report().key()));
    }

    @Test
    void roundBudgetsBoundTheCallsPerRound() {
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND)));
        strategist.answerLast();
        Scheduler.Outcome second = scheduler.submit(report(11, CallKind.DEEP, Priority.BACKGROUND));
        assertTrue(assertInstanceOf(Scheduler.Outcome.Rejected.class, second).reason().contains("deep"));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(12, CallKind.DRAFT, Priority.BACKGROUND)));
        strategist.answerLast();
        assertInstanceOf(Scheduler.Outcome.Rejected.class, scheduler.submit(report(13, CallKind.DRAFT, Priority.BACKGROUND)));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(14, CallKind.DEEP, Priority.URGENT)), "one urgent re-plan");
        strategist.answerLast();
        assertInstanceOf(Scheduler.Outcome.Rejected.class, scheduler.submit(report(15, CallKind.DRAFT, Priority.URGENT)));
        // Next round: fresh budgets.
        SituationReport base = report(20, CallKind.DEEP, Priority.BACKGROUND);
        SituationReport nextRound = new SituationReport(base.gameId(), base.seat(), base.seq(), base.callKind(), base.priority(),
                base.deadlineMs(), base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), base.lastPlan(), base.memo(), base.deviations(),
                base.budget(), base.delta(), base.universe(), new Assumptions(20, 3, "CP_RACE", "h", List.of()));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(nextRound));
        assertEquals(3, scheduler.stats().rejected());
        assertEquals(3, scheduler.cache("player1").size());
        assertEquals(14, scheduler.latest("player1").orElseThrow().basedOnSeq());
    }

    @Test
    void noPlanAndInvalidAnswersEndTheWaitWithoutAPlan() throws Exception {
        SituationReport r = report(10, CallKind.DEEP, Priority.BACKGROUND);
        scheduler.submit(r);
        strategist.last().future().complete(PlanResponse.NoPlan.of("refusal"));
        assertTrue(scheduler.await("player1", 10, CallKind.DEEP, Duration.ofSeconds(1)).isEmpty());
        assertEquals(Optional.of("no plan: refusal"), scheduler.outcomeOf(r.key()));
        assertEquals(Map1.of("refusal", 1L), scheduler.stats().noPlanReasons());
        // A plan naming an unknown planet is refused at the scheduler even if an adapter let it through.
        SituationReport draft = report(11, CallKind.DRAFT, Priority.BACKGROUND);
        scheduler.submit(draft);
        var bad = Reports.roundPlan();
        var body = new ai.api.RoundPlan(bad.plays(), List.of(new ai.api.RoundPlan.OrderIntent(ai.api.RoundPlan.OrderKind.BUILD, "korhal", "",
                ai.api.RoundPlan.StackPreference.ANY)), bad.buildPriorities(), bad.researchPriorities(), bad.aggression(), bad.holdAreas(),
                bad.targetAreas(), bad.postures(), bad.retreatPolicy(), bad.contingencies(), bad.notes());
        strategist.last().future().complete(new PlanResponse.Planned(Reports.plan(draft, body)));
        assertTrue(scheduler.await("player1", 11, CallKind.DRAFT, Duration.ofSeconds(1)).isEmpty());
        assertTrue(scheduler.outcomeOf(draft.key()).orElseThrow().startsWith("invalid: orders.BUILD: unknown planet korhal"));
        assertEquals(2, scheduler.stats().noPlan());
    }

    @Test
    void closeCancelsEverythingInFlight() {
        scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND));
        scheduler.close();
        assertTrue(strategist.last().future().isCancelled());
        assertTrue(!scheduler.inFlight(report(10, CallKind.DEEP, Priority.BACKGROUND).key()));
    }

    /** {@code Map.of} with a name that does not clash with the test's other imports. */
    private static final class Map1 {
        static java.util.Map<String, Long> of(String k, long v) {
            return java.util.Map.of(k, v);
        }
    }
}
