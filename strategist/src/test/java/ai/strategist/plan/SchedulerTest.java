package ai.strategist.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Choice;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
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
        scheduler.submit(report(10, CallKind.REPAIR, Priority.BACKGROUND));
        ScriptedStrategist.Call first = strategist.last();
        // The round's background draft budget is one; the newer draft is the urgent re-plan.
        scheduler.submit(report(12, CallKind.REPAIR, Priority.URGENT));
        assertTrue(first.future().isCancelled(), "older call cancelled");
        assertEquals(1, scheduler.stats().cancelled());
        assertTrue(scheduler.await("player1", 10, CallKind.REPAIR, Duration.ofSeconds(1)).isEmpty(), "a cancelled call ends the wait");
        strategist.answerLast();
        assertEquals(12, scheduler.await("player1", 12, CallKind.REPAIR, Duration.ofSeconds(1)).orElseThrow().basedOnSeq());
        // The cancelled call's late answer (if it came) is ignored: nothing stored under seq 10.
        first.future().obtrudeValue(new PlanResponse.Planned(Reports.plan(first.report(), Reports.roundPlan())));
        assertTrue(scheduler.cache("player1").byKey("player1", 10, CallKind.REPAIR).isEmpty());
    }

    @Test
    void urgentPreemptsBackgroundWorkOfTheSeatOnly() {
        scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND));
        ScriptedStrategist.Call deep = strategist.last();
        scheduler.submit(Reports.report("player2", 10, CallKind.DEEP));
        ScriptedStrategist.Call other = strategist.last();
        scheduler.submit(report(11, CallKind.REPAIR, Priority.URGENT));
        assertTrue(deep.future().isCancelled(), "the seat's background deep plan is pre-empted");
        assertTrue(!other.future().isCancelled(), "another seat's work is untouched");
        assertEquals(Optional.of("cancelled: pre-empted"), scheduler.outcomeOf(deep.report().key()));
    }

    @Test
    void invalidatedAssumptionsCancelTheCallInFlight() {
        scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND));
        ScriptedStrategist.Call deep = strategist.last();
        SituationReport base = report(11, CallKind.REPAIR, Priority.BACKGROUND);
        SituationReport boardChanged = new SituationReport(base.gameId(), base.seat(), base.seq(), base.callKind(), base.priority(),
                base.deadlineMs(), base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), base.lastPlan(),
                base.budget(), base.delta(), base.question(), base.universe(), new Assumptions(11, 2, "CP_RACE", "h2", List.of()));
        scheduler.submit(boardChanged);
        assertTrue(deep.future().isCancelled());
        assertEquals(Optional.of("cancelled: invalidated"), scheduler.outcomeOf(deep.report().key()));
    }

    @Test
    void roundBudgetsBoundTheCallsPerRound() {
        Scheduler scheduler = new Scheduler(strategist, PlanRequest::of, clock, new Scheduler.Limits(1, 1, 2));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(10, CallKind.DEEP, Priority.BACKGROUND)));
        strategist.answerLast();
        Scheduler.Outcome second = scheduler.submit(report(11, CallKind.DEEP, Priority.BACKGROUND));
        assertTrue(assertInstanceOf(Scheduler.Outcome.Rejected.class, second).reason().contains("deep"));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(12, CallKind.REPAIR, Priority.BACKGROUND)));
        strategist.answerLast();
        assertInstanceOf(Scheduler.Outcome.Rejected.class, scheduler.submit(report(13, CallKind.REPAIR, Priority.BACKGROUND)));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(14, CallKind.DEEP, Priority.URGENT)), "the round's plan");
        strategist.answerLast();
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(report(15, CallKind.REPAIR, Priority.URGENT)), "and its repair");
        strategist.answerLast();
        assertInstanceOf(Scheduler.Outcome.Rejected.class, scheduler.submit(report(16, CallKind.REPAIR, Priority.URGENT)));
        // Next round: fresh budgets.
        SituationReport base = report(20, CallKind.DEEP, Priority.BACKGROUND);
        SituationReport nextRound = new SituationReport(base.gameId(), base.seat(), base.seq(), base.callKind(), base.priority(),
                base.deadlineMs(), base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), base.lastPlan(),
                base.budget(), base.delta(), base.question(), base.universe(), new Assumptions(20, 3, "CP_RACE", "h", List.of()));
        assertInstanceOf(Scheduler.Outcome.Accepted.class, scheduler.submit(nextRound));
        assertEquals(3, scheduler.stats().rejected());
        assertEquals(4, scheduler.cache("player1").size());
        assertEquals(15, scheduler.latest("player1").orElseThrow().basedOnSeq());
    }

    @Test
    void noPlanAndInvalidAnswersEndTheWaitWithoutAPlan() throws Exception {
        SituationReport r = report(10, CallKind.DEEP, Priority.BACKGROUND);
        scheduler.submit(r);
        strategist.last().future().complete(PlanResponse.NoPlan.of("refusal"));
        assertTrue(scheduler.await("player1", 10, CallKind.DEEP, Duration.ofSeconds(1)).isEmpty());
        assertEquals(Optional.of("refusal"), scheduler.outcomeOf(r.key()));
        assertEquals(Map1.of("refusal", 1L), scheduler.stats().noPlanReasons());
        // A pick that is no option is refused at the scheduler even if an adapter let it through.
        SituationReport question = report(11, CallKind.CHOICE, Priority.URGENT);
        scheduler.submit(question);
        strategist.last().future().complete(new PlanResponse.Planned(new Plan("player1", 11, CallKind.CHOICE, question.assumptions(),
                RoundPlan.empty(), new Choice("", List.of(99)), Usage.NONE, "")));
        assertTrue(scheduler.await("player1", 11, CallKind.CHOICE, Duration.ofSeconds(1)).isEmpty());
        assertTrue(scheduler.outcomeOf(question.key()).orElseThrow().startsWith("invalid: picks: "));
        assertEquals(2, scheduler.stats().noPlan());
    }

    @Test
    void aPlanWithAMistakeIsHandedOverToBeCorrected() throws Exception {
        SituationReport r = report(10, CallKind.DEEP, Priority.URGENT);
        scheduler.submit(r);
        var body = new RoundPlan("", List.of(new RoundPlan.Order(RoundPlan.OrderKind.BUILD, "korhal", "", List.of(), List.of())), "");
        strategist.last().future().complete(new PlanResponse.Planned(Reports.plan(r, body)));
        assertEquals(body, scheduler.await("player1", 10, CallKind.DEEP, Duration.ofSeconds(1)).orElseThrow().plan());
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
