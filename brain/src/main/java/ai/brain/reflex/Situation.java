package ai.brain.reflex;

import ai.brain.board.Board;
import ai.brain.profile.PolicyProfile;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionContext;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import java.util.List;

/** Everything a reflex policy is handed for one decision. */
public record Situation(
        DecisionContext context, SeatInput input, SeatMemory memory, Board board, PolicyProfile profile, DecisionRng rng) {

    public <C extends Command> List<C> offered(Class<C> kind) {
        return input.legal().stream().filter(kind::isInstance).map(kind::cast).toList();
    }

    public <C extends Command> boolean offers(Class<C> kind) {
        return context.offers(kind);
    }

    public Cluster cluster() {
        return context.cluster();
    }

    /** Wraps a chosen command with its cluster and provider name. */
    public Decision decide(Command command, String provider) {
        return Decision.of(command, cluster(), provider);
    }

    public Decision decide(Command command, String provider, List<Candidate> candidates) {
        return new Decision(command, cluster(), provider, candidates);
    }

    /** Picks among candidates at the given temperature and wraps the result. */
    public Decision choose(List<Candidate> candidates, double temperature, String provider) {
        Candidate chosen = Choice.pick(candidates, temperature, rng);
        return new Decision(chosen.command(), cluster(), provider, candidates);
    }
}
