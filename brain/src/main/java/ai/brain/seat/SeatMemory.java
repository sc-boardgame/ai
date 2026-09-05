package ai.brain.seat;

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
 * face-down orders for the round (docs/implementation-plan.md §1) and the round counter derived
 * from {@code PlanningPhaseBegan} events (the engine's own {@code flow.round} only advances for a
 * Brood War scenario rule). Immutable; {@link #afterCommand} and {@link #afterEvent} return the
 * next memory.
 */
public record SeatMemory(PlayerId seat, int round, PVector<PlacedOrder> ownOrders, Optional<PlacedOrder> revealed) {

    public static SeatMemory fresh(PlayerId seat) {
        return new SeatMemory(seat, 0, TreePVector.empty(), Optional.empty());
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
            return new SeatMemory(seat, round, ownOrders.plus(
                    new PlacedOrder(place.type(), place.planet(), place.special(), cycle, Optional.empty())), revealed);
        }
        if (command instanceof Command.UsePreemptiveAction pre && pre.player().equals(seat)) {
            return new SeatMemory(seat, round, ownOrders.plus(
                    new PlacedOrder(pre.type(), pre.planet(), pre.special(), 0, Optional.empty())), revealed);
        }
        if (command instanceof Command.UseUnexpectedAction un && un.player().equals(seat)) {
            return new SeatMemory(seat, round, ownOrders.plus(
                    new PlacedOrder(un.type(), un.planet(), un.special(), ownOrders.size() + 1, Optional.empty())), revealed);
        }
        if (command instanceof Command.RevealOrder reveal && reveal.player().equals(seat)) {
            // EXEC-BG-030: the top-most of our tokens on that planet is the one that flips.
            List<PlacedOrder> ours = ownOrdersOn(reveal.planet());
            if (ours.isEmpty()) {
                return this;
            }
            PlacedOrder top = ours.get(ours.size() - 1);
            return new SeatMemory(seat, round, ownOrders.minus(top), Optional.of(top));
        }
        return this;
    }

    /** Records a redacted event this seat observed. */
    public SeatMemory afterEvent(RedactedEvent event) {
        return switch (event) {
            case RedactedEvent.PlanningPhaseBegan ignored ->
                    new SeatMemory(seat, round + 1, TreePVector.empty(), Optional.empty());
            case RedactedEvent.OrderRevealed r when r.owner().equals(seat) -> {
                if (revealed.isPresent() && revealed.get().planet().equals(r.planet()) && revealed.get().type() == r.type()) {
                    yield this; // already recorded from our own RevealOrder command
                }
                yield new SeatMemory(seat, round, remove(r.type(), r.planet()),
                        Optional.of(new PlacedOrder(r.type(), r.planet(), r.special(), 0, Optional.empty())));
            }
            default -> this;
        };
    }

    /** Attaches a playbook play instance to the most recent own placement on {@code planet}. */
    public SeatMemory withPlayInstance(PlanetId planet, OrderType type, String playInstance) {
        for (int i = ownOrders.size() - 1; i >= 0; i--) {
            PlacedOrder o = ownOrders.get(i);
            if (o.planet().equals(planet) && o.type() == type && o.playInstance().isEmpty()) {
                return new SeatMemory(seat, round, ownOrders.with(i,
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
