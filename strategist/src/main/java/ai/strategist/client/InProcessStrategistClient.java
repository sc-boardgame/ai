package ai.strategist.client;

import ai.api.SituationReport;
import ai.strategist.plan.Scheduler;
import java.time.Duration;

/** The in-process binding: the brain and the strategist share one {@link Scheduler} (arena, tests). */
public final class InProcessStrategistClient implements StrategistClient {

    private final Scheduler scheduler;

    public InProcessStrategistClient(Scheduler scheduler) {
        this.scheduler = scheduler;
    }

    public Scheduler scheduler() {
        return scheduler;
    }

    @Override
    public Answer ask(SituationReport report, Duration patience) {
        if (scheduler.submit(report) instanceof Scheduler.Outcome.Rejected r) {
            return Answer.none(r.reason());
        }
        try {
            return scheduler.await(report.seat(), report.seq(), report.callKind(), patience).map(Answer::of)
                    .orElseGet(() -> Answer.none(scheduler.whyNoPlan(report.seat(), report.seq(), report.callKind())));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Answer.none("interrupted");
        }
    }
}
