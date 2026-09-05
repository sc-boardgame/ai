package ai.sim;

import ai.brain.journal.DecisionRecord;
import engine.command.Rejection;
import engine.state.PlayerId;
import engine.state.Ruleset;
import engine.state.VictoryResolution;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What one arena game produced: how it ended, how long it took, every rejection (a bot bug) and,
 * if the engine stalled, the top frame it stalled in (an engine gap, docs/architecture.md §6.4).
 */
public record GameRecord(
        long seed,
        Ruleset ruleset,
        List<PlayerId> seats,
        Map<PlayerId, String> botNames,
        Outcome outcome,
        Set<PlayerId> winners,
        Optional<VictoryResolution> resolution,
        Map<PlayerId, Integer> conquestPoints,
        int commands,
        int rounds,
        Optional<String> stallFrame,
        List<RejectionRecord> rejections,
        long wallNanos,
        List<DecisionRecord> journal) {

    public enum Outcome {
        FINISHED,
        /** No seat had a legal command while the game was not over (an engine gap). */
        STALLED,
        /** {@code legalCommands} or {@code reduce} threw (an engine defect); the frame and message are in {@code stallFrame}. */
        ENGINE_ERROR,
        STEP_CAP
    }

    /** One refused command — offered by the engine (or composed by the bot) and still refused. */
    public record RejectionRecord(PlayerId seat, long seq, String command, Rejection rejection) {
    }

    public boolean finished() {
        return outcome == Outcome.FINISHED;
    }
}
