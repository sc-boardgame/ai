package ai.brain.router;

import engine.command.Command;
import engine.state.Frame;
import java.util.Optional;
import java.util.Set;

/**
 * The router's classification of one {@code SeatInput}: the cluster, the top flow frame it was read
 * from, and the set of offered command kinds.
 */
public record DecisionContext(Cluster cluster, Optional<Frame> topFrame, Set<Class<? extends Command>> kinds) {

    public boolean offers(Class<? extends Command> kind) {
        return kinds.contains(kind);
    }

    public <F extends Frame> Optional<F> frame(Class<F> type) {
        return topFrame.filter(type::isInstance).map(type::cast);
    }
}
