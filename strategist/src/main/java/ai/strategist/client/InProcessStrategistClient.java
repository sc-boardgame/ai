package ai.strategist.client;

import ai.api.CallKind;
import ai.api.Plan;
import ai.api.SituationReport;
import ai.strategist.plan.Scheduler;
import java.time.Duration;
import java.util.Optional;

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
    public boolean submit(SituationReport report) {
        return !(scheduler.submit(report) instanceof Scheduler.Outcome.Rejected);
    }

    @Override
    public Optional<Plan> await(String seat, long seq, CallKind kind, Duration timeout) {
        try {
            return scheduler.await(seat, seq, kind, timeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    @Override
    public Optional<Plan> latest(String seat) {
        return scheduler.latest(seat);
    }
}
