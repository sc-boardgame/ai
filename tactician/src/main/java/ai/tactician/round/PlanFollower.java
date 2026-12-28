package ai.tactician.round;

import ai.brain.board.Board;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.reflex.Situation;
import ai.brain.router.DecisionContext;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlaybookOrderPlanner;
import ai.playbook.PlanExecutor;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.state.PlayerId;

/** A seat that follows one round plan and leaves everything else to the reflex layer: the rollout player. */
final class PlanFollower implements Bot {

    private final PlayerId seat;
    private final Catalog catalog;
    private final long gameSeed;
    private final PlanExecutor executor;
    private final ReflexBot reflex;

    PlanFollower(PlayerId seat, Catalog catalog, long gameSeed, PlanExecutor executor) {
        this.seat = seat;
        this.catalog = catalog;
        this.gameSeed = gameSeed;
        this.executor = executor;
        this.reflex = new ReflexBot(seat, catalog, PolicyProfile.DEFAULT, gameSeed, new PlaybookOrderPlanner());
    }

    PlanExecutor executor() {
        return executor;
    }

    @Override
    public PlayerId seat() {
        return seat;
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        DecisionContext context = DecisionRouter.classify(input.view(), input.legal());
        Situation s = new Situation(context, input, memory, new Board(input.view(), catalog), PolicyProfile.DEFAULT,
                DecisionRng.of(gameSeed, seat, input.seq()));
        // The rehearsal is about the plan's own orders: an extra one is a question of its own.
        for (Command c : input.legal()) {
            if (c instanceof Command.DeclinePreemptiveAction || c instanceof Command.DeclineUnexpectedAction) {
                return s.decide(c, "plan");
            }
        }
        return executor.decide(s).orElseGet(() -> reflex.decide(executor.open(s), memory));
    }
}
