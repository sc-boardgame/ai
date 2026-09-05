package ai.brain.reflex.policies;

import ai.brain.plan.OrderPlanner;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.command.Command;
import java.util.List;
import java.util.Optional;

/**
 * The Planning phase: hands {@code PlaceOrder} choices to the {@link OrderPlanner}; Defend orders
 * ({@code DEF-BW-*}) go where an enemy can reach our base; the end-of-phase bonus-order choices are
 * declined by the reflex layer.
 */
public final class PlanningPolicy implements Policy {

    private final OrderPlanner planner;

    public PlanningPolicy(OrderPlanner planner) {
        this.planner = planner;
    }

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case PLANNING_PLACE_ORDER -> {
                List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
                List<Candidate> ranked = planner.rank(s, offered);
                yield Optional.of(s.choose(ranked, s.profile().temperature().strategic(), planner.name()));
            }
            case PLANNING_DEFEND_ORDER -> Optional.empty();
            case PLANNING_CLOSE_CHOICE -> Optional.empty();
            default -> Optional.empty();
        };
    }
}
