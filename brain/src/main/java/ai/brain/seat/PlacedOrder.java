package ai.brain.seat;

import engine.state.OrderType;
import engine.state.PlanetId;
import java.util.Optional;

/**
 * One of our own face-down orders this round, as remembered from the {@code PlaceOrder} we
 * submitted — the redacted view never shows even the owner his own order types
 * (docs/implementation-plan.md §1). {@code playInstance} names the playbook play it belongs to, if
 * any.
 */
public record PlacedOrder(OrderType type, PlanetId planet, boolean special, int cycle, Optional<String> playInstance) {
}
