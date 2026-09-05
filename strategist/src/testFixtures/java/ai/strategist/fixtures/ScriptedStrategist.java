package ai.strategist.fixtures;

import ai.api.SituationReport;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Strategist;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A strategist whose futures the test completes by hand, so scheduler behaviour (single flight,
 * cancellation, pre-emption, long-polling) can be scripted deterministically.
 */
public final class ScriptedStrategist implements Strategist {

    public record Call(SituationReport report, CompletableFuture<PlanResponse> future) {
    }

    private final List<Call> calls = new ArrayList<>();

    @Override
    public synchronized CompletableFuture<PlanResponse> plan(PlanRequest request) {
        CompletableFuture<PlanResponse> f = new CompletableFuture<>();
        calls.add(new Call(request.report(), f));
        return f;
    }

    public synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    public synchronized Call last() {
        return calls.get(calls.size() - 1);
    }

    /** Completes the last call with the fixture plan for its report. */
    public void answerLast() {
        Call c = last();
        c.future().complete(new PlanResponse.Planned(Reports.plan(c.report(), Reports.roundPlan())));
    }

    @Override
    public String name() {
        return "scripted";
    }
}
