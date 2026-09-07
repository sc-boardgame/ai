package ai.brain.belief;

import engine.state.OrderType;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import java.util.EnumMap;
import java.util.Map;
import org.pcollections.HashTreePMap;
import org.pcollections.PMap;

/**
 * The belief model's per-opponent placement habits (docs/architecture.md §5.5): how many orders of
 * each type every player has revealed over the whole game so far, learned from the public
 * {@code OrderRevealed} events ({@code EXEC-BG-030}). Unlike {@link ai.brain.seat.SeatMemory}'s
 * per-round reveal list — which is what a player has already spent this round — these counts never
 * reset, so a seat that keeps Researching at home or keeps stacking Mobilizes is sampled that way
 * by the determinizer from the second round on ({@link OrderPriors#weight(OrderPriors.Context,
 * OrderType, Map, double)}). Only what the seat could see feeds it; nothing here reads a face.
 */
public record OpponentOrderHabits(PMap<PlayerId, PMap<OrderType, Integer>> revealed) {

    public static final OpponentOrderHabits NONE = new OpponentOrderHabits(HashTreePMap.empty());

    /** How many orders of each type {@code player} has revealed this game; an empty map for a stranger. */
    public Map<OrderType, Integer> of(PlayerId player) {
        Map<OrderType, Integer> out = new EnumMap<>(OrderType.class);
        PMap<OrderType, Integer> counts = revealed.get(player);
        if (counts != null) {
            out.putAll(counts);
        }
        return out;
    }

    /** Orders {@code player} has revealed this game, all types together. */
    public int total(PlayerId player) {
        return of(player).values().stream().mapToInt(Integer::intValue).sum();
    }

    public OpponentOrderHabits afterEvent(RedactedEvent event) {
        if (!(event instanceof RedactedEvent.OrderRevealed r)) {
            return this;
        }
        PMap<OrderType, Integer> counts = revealed.getOrDefault(r.owner(), HashTreePMap.empty());
        return new OpponentOrderHabits(revealed.plus(r.owner(), counts.plus(r.type(), counts.getOrDefault(r.type(), 0) + 1)));
    }
}
