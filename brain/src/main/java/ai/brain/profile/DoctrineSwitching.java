package ai.brain.profile;

import ai.brain.belief.Tempo;
import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.eval.Evaluator;
import engine.state.PlayerId;
import java.util.Optional;

/**
 * Mid-game doctrine switching (docs/architecture.md §5.8, randomization level 3): each doctrine's
 * exit condition from the doctrine table, evaluated on the redacted view at the start of a round,
 * and the fallback it switches to. Pure; the bot applies the switch and journals it.
 */
public final class DoctrineSwitching {

    private DoctrineSwitching() {
    }

    public static Optional<Doctrine> exit(Board b, int round, Doctrine current) {
        PlayerId me = b.me();
        Tempo tempo = Tempo.of(b, round);
        int myCp = b.conquestPoints(me);
        int leader = b.state().players().keySet().stream().filter(p -> !b.friendly(p)).mapToInt(b::conquestPoints).max().orElse(0);
        return switch (current) {
            case SPECIAL_VICTORY_RUSH -> round >= 4 && Evaluator.objectiveProgress(b, me) <= 0.34
                    ? Optional.of(Doctrine.CP_RACE) : Optional.empty();
            case CP_RACE -> round > 4 && leader - myCp >= 5 ? Optional.of(Doctrine.DENIAL) : Optional.empty();
            case ECONOMY_BOOM -> {
                ThreatMap threats = ThreatMap.forPlayer(b, me);
                boolean homeThreatened = b.basesOf(me).stream().anyMatch(base ->
                        threats.at(base.planet()).units() > b.unitsOf(me, base.planet()).size());
                yield homeThreatened ? Optional.of(Doctrine.TURTLE) : Optional.empty();
            }
            case TURTLE -> tempo.endDrawsNear() >= 1 && myCp < leader ? Optional.of(Doctrine.CP_RACE) : Optional.empty();
            case DENIAL -> myCp > leader ? Optional.of(Doctrine.CP_RACE) : Optional.empty();
        };
    }
}
