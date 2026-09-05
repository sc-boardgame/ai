package ai.brain.plan;

import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import engine.command.Command;
import java.util.List;

/**
 * Ranks the offered {@code PlaceOrder}s for one Planning-phase placement (docs/architecture.md
 * §5.3, {@code PLANNING_PLACE_ORDER}). The brain ships a heuristic planner; the playbook module
 * supplies the play-driven one.
 */
public interface OrderPlanner {

    List<Candidate> rank(Situation s, List<Command.PlaceOrder> offered);

    /** The name the journal records as provider. */
    String name();
}
