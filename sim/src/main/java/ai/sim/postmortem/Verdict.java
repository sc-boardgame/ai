package ai.sim.postmortem;

import ai.brain.router.Cluster;
import engine.command.Command;
import engine.state.PlayerId;
import java.util.List;

/**
 * One decision rated in hindsight (docs/architecture.md §5.9, §8): every candidate replayed from
 * the true state and scored by the evaluator at the horizon, the best of them, and the regret —
 * how much the bot's choice fell short of the best. {@code bestWasCandidate} says whether the bot
 * even considered the best command: a miss there is a candidate-generator defect, a regret with the
 * best on the list a scorer defect (docs/fixing-bot-behaviour.md §3.2's reading of a journal line).
 */
public record Verdict(
        String source,
        long seed,
        PlayerId seat,
        long seq,
        int round,
        Cluster cluster,
        String provider,
        Command chosen,
        double chosenScore,
        Command best,
        double bestScore,
        boolean bestWasCandidate,
        List<Scored> scores) {

    /** A candidate's mean evaluator score over the samples it completed, and whether the bot had it on its list. */
    public record Scored(Command command, double score, int completed, boolean wasCandidate, double botScore) {
    }

    public Verdict {
        scores = List.copyOf(scores);
    }

    public double regret() {
        return Math.max(0.0, bestScore - chosenScore);
    }

    /** The bot ranked the right command below a worse one — the scorer's fault, not the shortlist's. */
    public boolean misranked() {
        return bestWasCandidate && regret() > 0;
    }
}
