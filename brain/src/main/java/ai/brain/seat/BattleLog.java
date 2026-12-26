package ai.brain.seat;

import engine.state.BattleOutcome;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import java.util.List;
import java.util.Optional;
import org.pcollections.HashTreePMap;
import org.pcollections.PMap;
import org.pcollections.PVector;
import org.pcollections.TreePVector;

/**
 * The battles of this round and of the round before, as every player saw them: the board shows
 * only who stands where afterwards. Immutable; {@link #afterEvent} returns the next log.
 */
public record BattleLog(PVector<Battle> thisRound, PVector<Battle> lastRound, PMap<PlayerId, PVector<String>> losses, Optional<BattleOutcome> outcome) {

    public static final BattleLog NONE = new BattleLog(TreePVector.empty(), TreePVector.empty(), HashTreePMap.empty(), Optional.empty());

    /** One battle; {@code losses} are unit names, those lost in the retreat included. */
    public record Battle(PlanetId planet, int area, PlayerId attacker, PlayerId defender, boolean taken, PMap<PlayerId, PVector<String>> losses) {

        public List<String> lostBy(PlayerId player) {
            return losses.getOrDefault(player, TreePVector.empty());
        }
    }

    public BattleLog afterEvent(RedactedEvent event) {
        return switch (event) {
            case RedactedEvent.PlanningPhaseBegan ignored -> new BattleLog(TreePVector.empty(), thisRound, HashTreePMap.empty(), Optional.empty());
            case RedactedEvent.OrderTokenPlacedInBattle ignored -> new BattleLog(thisRound, lastRound, HashTreePMap.empty(), Optional.empty());
            case RedactedEvent.UnitDestroyed d -> new BattleLog(thisRound, lastRound,
                    losses.plus(d.player(), losses.getOrDefault(d.player(), TreePVector.empty()).plus(d.unit().type().key())), outcome);
            case RedactedEvent.BattleOutcomeDetermined o -> new BattleLog(thisRound, lastRound, losses, Optional.of(o.outcome()));
            case RedactedEvent.BattleConcluded c -> new BattleLog(thisRound.plus(new Battle(c.planet(), c.areaIndex(), c.attacker(), c.defender(),
                    outcome.filter(o -> o == BattleOutcome.ATTACKER_WINS || o == BattleOutcome.ATTACKER_WINS_BY_DEFENDER_ASSIST).isPresent(), losses)),
                    lastRound, HashTreePMap.empty(), Optional.empty());
            default -> this;
        };
    }
}
