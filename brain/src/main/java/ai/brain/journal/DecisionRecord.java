package ai.brain.journal;

import ai.brain.router.Cluster;
import engine.state.PlayerId;
import java.util.List;
import java.util.Optional;

/**
 * One journaled decision (docs/architecture.md §5.9): what the seat saw ({@code seq}, round), how
 * it was routed, which provider answered, what was chosen, the candidates it weighed (as text, with
 * scores) and how long it took.
 */
public record DecisionRecord(
        PlayerId seat,
        long seq,
        int round,
        Cluster cluster,
        String provider,
        String command,
        List<ScoredCandidate> candidates,
        Optional<String> playInstance,
        long wallNanos) {

    public record ScoredCandidate(String command, double score) {
    }

    public DecisionRecord {
        candidates = List.copyOf(candidates);
    }
}
