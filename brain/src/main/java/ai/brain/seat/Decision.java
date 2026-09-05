package ai.brain.seat;

import ai.brain.router.Cluster;
import engine.command.Command;
import java.util.List;

/**
 * A bot's answer to a {@link SeatInput}: the command to submit, the decision cluster it was routed
 * to, the provider (policy) that produced it, and the candidates it weighed. Everything here is
 * what the journal records (docs/architecture.md §5.9).
 */
public record Decision(Command command, Cluster cluster, String provider, List<Candidate> candidates) {

    public Decision {
        candidates = List.copyOf(candidates);
    }

    public static Decision of(Command command, Cluster cluster, String provider) {
        return new Decision(command, cluster, provider, List.of(new Candidate(command, 0.0)));
    }
}
