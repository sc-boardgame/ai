package ai.strategist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import ai.api.CallKind;
import ai.api.SituationReport;
import ai.strategist.fixtures.Reports;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** S2 done-when: a recorded replay test. */
class RecordedStrategistTest {

    /** Answers every request with the fixture plan. */
    private static final Strategist SCRIPTED = new Strategist() {
        @Override
        public CompletableFuture<PlanResponse> plan(PlanRequest request) {
            SituationReport r = request.report();
            return CompletableFuture.completedFuture(r.seq() == 99
                    ? PlanResponse.NoPlan.of("scripted failure")
                    : new PlanResponse.Planned(Reports.plan(r, Reports.roundPlan())));
        }

        @Override
        public String name() {
            return "scripted";
        }
    };

    @Test
    void whatTheRecorderWritesTheReplayerAnswersByKey() throws Exception {
        StringWriter out = new StringWriter();
        RecordingStrategist recorder = new RecordingStrategist(SCRIPTED, out);
        PlanResponse deep = recorder.plan(PlanRequest.of(Reports.report("player1", 42, CallKind.DEEP))).get();
        PlanResponse draft = recorder.plan(PlanRequest.of(Reports.report("player2", 7, CallKind.REPAIR))).get();
        PlanResponse failed = recorder.plan(PlanRequest.of(Reports.report("player1", 99, CallKind.REPAIR))).get();
        assertEquals(3, recorder.recordings().size());

        RecordedStrategist replay = RecordedStrategist.read(new StringReader(out.toString()));
        assertEquals(3, replay.size());
        assertEquals(deep, replay.plan(PlanRequest.of(Reports.report("player1", 42, CallKind.DEEP))).get());
        assertEquals(draft, replay.plan(PlanRequest.of(Reports.report("player2", 7, CallKind.REPAIR))).get());
        assertEquals(failed, replay.plan(PlanRequest.of(Reports.report("player1", 99, CallKind.REPAIR))).get());
        // Same seat and seq, other call kind: a different key.
        PlanResponse.NoPlan missing = assertInstanceOf(PlanResponse.NoPlan.class,
                replay.plan(PlanRequest.of(Reports.report("player1", 42, CallKind.REPAIR))).get());
        assertEquals("not recorded", missing.reason());
    }

    @Test
    void nullStrategistNeverPlans() throws Exception {
        PlanResponse r = NullStrategist.INSTANCE.plan(PlanRequest.of(Reports.report())).get();
        assertInstanceOf(PlanResponse.NoPlan.class, r);
        assertEquals("null", NullStrategist.INSTANCE.name());
    }

    @Test
    void budgetedStrategistMetersAndDowngradesAtTheCap() throws Exception {
        TokenMeter meter = new TokenMeter(300);
        BudgetedStrategist s = new BudgetedStrategist(SCRIPTED, meter);
        assertInstanceOf(PlanResponse.Planned.class, s.plan(PlanRequest.of(Reports.report("player1", 1, CallKind.DEEP))).get());
        assertEquals(150, meter.game("game-1").total());
        assertInstanceOf(PlanResponse.Planned.class, s.plan(PlanRequest.of(Reports.report("player2", 2, CallKind.DEEP))).get());
        assertEquals(300, meter.game("game-1").total());
        assertEquals(150, meter.seat("game-1", "player2").total());
        assertEquals(List.of(1, 1), List.of(meter.calls("game-1", "player1"), meter.calls("game-1", "player2")));
        PlanResponse.NoPlan capped = assertInstanceOf(PlanResponse.NoPlan.class,
                s.plan(PlanRequest.of(Reports.report("player1", 3, CallKind.REPAIR))).get());
        assertEquals("token cap reached for game game-1", capped.reason());
        assertEquals(300, meter.total().total(), "a capped call costs nothing");
        assertEquals(false, new TokenMeter(0).exhausted("game-1"), "no cap");
        assertEquals(List.of(false, true), List.of(new TokenMeter(300, 299).exhausted("game-1"), new TokenMeter(300, 300).exhausted("game-1")),
                "what was used before a restart counts");
    }
}
