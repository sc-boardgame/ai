package ai.brain.seat;

import ai.brain.router.Cluster;
import engine.command.Command;
import java.util.List;
import java.util.Optional;

/**
 * A bot's answer to a {@link SeatInput}: the command to submit, the decision cluster it was routed
 * to, the provider (policy) that produced it, and the candidates it weighed. Everything here is
 * what the journal records (docs/architecture.md §5.9).
 */
public record Decision(
        Command command, Cluster cluster, String provider, List<Candidate> candidates, Optional<String> playInstance) {

    public Decision {
        candidates = List.copyOf(candidates);
    }

    public Decision(Command command, Cluster cluster, String provider, List<Candidate> candidates) {
        this(command, cluster, provider, candidates, Optional.empty());
    }

    public static Decision of(Command command, Cluster cluster, String provider) {
        return new Decision(command, cluster, provider, List.of(new Candidate(command, 0.0)));
    }

    /** The same decision, labelled with the playbook play instance it serves (docs/architecture.md §5.13). */
    public Decision withPlayInstance(String instance) {
        return new Decision(command, cluster, provider, candidates, Optional.of(instance));
    }
}
