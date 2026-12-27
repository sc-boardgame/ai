package ai.strategist.client;

import ai.api.GameReview;
import ai.api.SituationReport;
import ai.api.TableTalk;
import ai.strategist.plan.Scheduler;
import java.time.Duration;
import java.util.function.Function;

/** The in-process binding: the brain and the strategist share one {@link Scheduler} (arena, tests). */
public final class InProcessStrategistClient implements StrategistClient {

    private final Scheduler scheduler;
    private final Function<GameReview, GameReview.Answer> reviewer;
    private final Function<TableTalk, TableTalk.Answer> talker;

    public InProcessStrategistClient(Scheduler scheduler) {
        this(scheduler, r -> GameReview.Answer.none("nobody looks back at this game"), t -> TableTalk.Answer.none("nobody chats"));
    }

    public InProcessStrategistClient(Scheduler scheduler, Function<GameReview, GameReview.Answer> reviewer,
                                     Function<TableTalk, TableTalk.Answer> talker) {
        this.scheduler = scheduler;
        this.reviewer = reviewer;
        this.talker = talker;
    }

    @Override
    public GameReview.Answer review(GameReview review, Duration patience) {
        return reviewer.apply(review);
    }

    @Override
    public TableTalk.Answer talk(TableTalk talk, Duration patience) {
        return talker.apply(talk);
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
