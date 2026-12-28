package ai.brain.seat;

import ai.brain.belief.CardKnowledge;
import ai.brain.belief.OpponentOrderHabits;
import engine.command.Command;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import java.util.List;
import java.util.Optional;
import org.pcollections.PVector;
import org.pcollections.TreePVector;

/**
 * What a seat has to remember across decisions because the view does not carry it: its own
 * face-down orders for the round (docs/implementation-plan.md §1) and the round of the last
 * {@code PlanningPhaseBegan} event, plus the belief model's accumulated knowledge — cards known in hand
 * every player's revealed-order habits and the last round's battles, which outlive the round. Immutable;
 * {@link #afterCommand} and {@link #afterEvent} return the next memory.
 */
public record SeatMemory(
        PlayerId seat, int round, PVector<PlacedOrder> ownOrders, Optional<PlacedOrder> revealed,
        PVector<RevealedOrder> revealedThisRound, CardKnowledge cards, OpponentOrderHabits habits,
        BattleLog battles, BeforeMoves<SeatMemory> beforeMoves) {

    /** A public reveal this round ({@code EXEC-BG-030}): whose token, which type, where. */
    public record RevealedOrder(PlayerId owner, OrderType type, PlanetId planet, boolean special) {
    }

    public static SeatMemory fresh(PlayerId seat) {
        return new SeatMemory(seat, 0, TreePVector.empty(), Optional.empty(), TreePVector.empty(), CardKnowledge.NONE,
                OpponentOrderHabits.NONE, BattleLog.NONE, BeforeMoves.none());
    }

    private SeatMemory with(PVector<PlacedOrder> orders, Optional<PlacedOrder> revealedNow) {
        return new SeatMemory(seat, round, orders, revealedNow, revealedThisRound, cards, habits, battles, beforeMoves);
    }

    /** Orders {@code owner} has revealed this round, in order — what is no longer in his supply. */
    public List<RevealedOrder> revealedBy(PlayerId owner) {
        return revealedThisRound.stream().filter(r -> r.owner().equals(owner)).toList();
    }

    /** The most recent reveal by anyone this round, if any. */
    public Optional<RevealedOrder> lastRevealed() {
        return revealedThisRound.isEmpty() ? Optional.empty() : Optional.of(revealedThisRound.get(revealedThisRound.size() - 1));
    }

    /** {@link #afterCommand(Command)} plus the play instance the decision named, if any. */
    public SeatMemory afterDecision(Decision decision) {
        SeatMemory next = afterCommand(decision.command());
        if (decision.playInstance().isPresent() && decision.command() instanceof Command.PlaceOrder place) {
            return next.withPlayInstance(place.planet(), place.type(), decision.playInstance().get());
        }
        return next;
    }

    /** Records the effect of a command this seat just submitted (and the engine accepted). */
    public SeatMemory afterCommand(Command command) {
        if (command instanceof Command.PlaceOrder place && place.player().equals(seat)) {
            int cycle = ownOrders.size() + 1;
            return with(ownOrders.plus(
                    new PlacedOrder(place.type(), place.planet(), place.special(), cycle, Optional.empty())), revealed);
        }
        if (command instanceof Command.UsePreemptiveAction pre && pre.player().equals(seat)) {
            return with(ownOrders.plus(
                    new PlacedOrder(pre.type(), pre.planet(), pre.special(), 0, Optional.empty())), revealed);
        }
        if (command instanceof Command.UseUnexpectedAction un && un.player().equals(seat)) {
            return with(ownOrders.plus(
                    new PlacedOrder(un.type(), un.planet(), un.special(), ownOrders.size() + 1, Optional.empty())), revealed);
        }
        if (command instanceof Command.RevealOrder reveal && reveal.player().equals(seat)) {
            // EXEC-BG-030: the top-most of our tokens on that planet is the one that flips.
            List<PlacedOrder> ours = ownOrdersOn(reveal.planet());
            if (ours.isEmpty()) {
                return this;
            }
            PlacedOrder top = ours.get(ours.size() - 1);
            return with(ownOrders.minus(top), Optional.of(top));
        }
        return this;
    }

    /** Records a redacted event this seat observed. */
    public SeatMemory afterEvent(RedactedEvent event) {
        Optional<SeatMemory> undone = beforeMoves.broughtBack(event);
        if (undone.isPresent()) {
            return undone.get();
        }
        BeforeMoves<SeatMemory> nextMoves = beforeMoves.afterEvent(event, this);
        CardKnowledge nextCards = cards.afterEvent(event);
        OpponentOrderHabits nextHabits = habits.afterEvent(event);
        BattleLog nextBattles = battles.afterEvent(event);
        return switch (event) {
            case RedactedEvent.PlanningPhaseBegan began ->
                    new SeatMemory(seat, began.round(), TreePVector.empty(), Optional.empty(), TreePVector.empty(), nextCards, nextHabits,
                            nextBattles, nextMoves);
            case RedactedEvent.OrderRevealed r -> {
                PVector<RevealedOrder> reveals = revealedThisRound.plus(
                        new RevealedOrder(r.owner(), r.type(), r.planet(), r.special()));
                if (!r.owner().equals(seat)) {
                    yield new SeatMemory(seat, round, ownOrders, revealed, reveals, nextCards, nextHabits, nextBattles, nextMoves);
                }
                if (revealed.isPresent() && revealed.get().planet().equals(r.planet()) && revealed.get().type() == r.type()) {
                    // recorded from our own RevealOrder
                    yield new SeatMemory(seat, round, ownOrders, revealed, reveals, nextCards, nextHabits, nextBattles, nextMoves);
                }
                yield new SeatMemory(seat, round, remove(r.type(), r.planet()),
                        Optional.of(new PlacedOrder(r.type(), r.planet(), r.special(), 0, Optional.empty())), reveals, nextCards,
                        nextHabits, nextBattles, nextMoves);
            }
            default -> nextCards == cards && nextBattles == battles && nextMoves == beforeMoves ? this
                    : new SeatMemory(seat, round, ownOrders, revealed, revealedThisRound, nextCards, habits, nextBattles, nextMoves);
        };
    }

    /** Attaches a playbook play instance to the most recent own placement on {@code planet}. */
    public SeatMemory withPlayInstance(PlanetId planet, OrderType type, String playInstance) {
        for (int i = ownOrders.size() - 1; i >= 0; i--) {
            PlacedOrder o = ownOrders.get(i);
            if (o.planet().equals(planet) && o.type() == type && o.playInstance().isEmpty()) {
                return with(ownOrders.with(i,
                        new PlacedOrder(o.type(), o.planet(), o.special(), o.cycle(), Optional.of(playInstance))), revealed);
            }
        }
        return this;
    }

    /** Our own still-face-down orders on {@code planet}, in placement order (bottom first). */
    public List<PlacedOrder> ownOrdersOn(PlanetId planet) {
        return ownOrders.stream().filter(o -> o.planet().equals(planet)).toList();
    }

    public boolean hasOwnOrder(PlanetId planet, OrderType type) {
        return ownOrders.stream().anyMatch(o -> o.planet().equals(planet) && o.type() == type);
    }

    private PVector<PlacedOrder> remove(OrderType type, PlanetId planet) {
        // The most recently placed matching token is the one on top, hence the one revealed.
        for (int i = ownOrders.size() - 1; i >= 0; i--) {
            PlacedOrder o = ownOrders.get(i);
            if (o.planet().equals(planet) && o.type() == type) {
                return ownOrders.minus(i);
            }
        }
        return ownOrders;
    }
}
