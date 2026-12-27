package ai.strategist.client;

import ai.api.GameReview;
import ai.api.SituationReport;
import ai.strategist.plan.Scheduler;
import java.time.Duration;
import java.util.function.Function;

/** The in-process binding: the brain and the strategist share one {@link Scheduler} (arena, tests). */
public final class InProcessStrategistClient implements StrategistClient {

    private final Scheduler scheduler;
    private final Function<GameReview, GameReview.Answer> reviewer;

    public InProcessStrategistClient(Scheduler scheduler) {
        this(scheduler, r -> GameReview.Answer.none("nobody looks back at this game"));
    }

    public InProcessStrategistClient(Scheduler scheduler, Function<GameReview, GameReview.Answer> reviewer) {
        this.scheduler = scheduler;
        this.reviewer = reviewer;
    }

    @Override
    public GameReview.Answer review(GameReview review, Duration patience) {
        return reviewer.apply(review);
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
