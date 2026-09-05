package ai.brain.reflex.policies;

import ai.brain.reflex.CommandKinds;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.command.Command;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The last provider in every chain and the answer to engine drift (docs/architecture.md §5.3,
 * "Unknown command kind"): prefer a confirm, then a pass, then a decline, then any acting command,
 * then an undo, and destroy own material only when nothing else is offered. Always answers.
 */
public final class DefaultPolicy implements Policy {

    public static final String NAME = "reflex.default";

    @Override
    public Optional<Decision> decide(Situation s) {
        List<Candidate> candidates = new ArrayList<>();
        for (Command c : s.input().legal()) {
            candidates.add(new Candidate(c, score(CommandKinds.preferenceOf(c))));
        }
        return Optional.of(s.choose(candidates, 0.0, NAME));
    }

    private static double score(CommandKinds.Preference p) {
        return switch (p) {
            case CONFIRM -> 5;
            case PASS -> 4;
            case DECLINE -> 3;
            case ACT -> 2;
            case UNDO -> 1;
            case DESTROY -> 0;
        };
    }
}
