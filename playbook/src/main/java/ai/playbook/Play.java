package ai.playbook;

import engine.rules.RuleId;
import engine.state.OrderType;
import java.util.List;

/**
 * A named, multi-order procedure (docs/architecture.md §5.13): what it is for, the orders it needs
 * and the relative stack placement that makes them execute in the right sequence
 * ({@code PLAN-BG-080}: the last token placed on a planet executes first), and the rules it relies
 * on. Preconditions and parameters live in {@link PlayFinder}, which grounds a play against a view
 * into {@link PlayInstance}s.
 */
public record Play(String name, String description, List<OrderSpec> orders, List<RuleId> rules) {

    /** Where in the placement cycle an order should go. */
    public enum Timing {
        /** Early cycles: it must end up at the bottom of the planet's stack. */
        EARLY,
        /** Late cycles: it must end up on top, executing first and hard to cover. */
        LATE,
        /** Any cycle. */
        ANY
    }

    /** Which of the instance's planets the order is placed on. */
    public enum Where {
        TARGET,
        SOURCE
    }

    /**
     * One order of the pattern. {@code mustStayBelow} names the index of another order in the same
     * play that has to be placed later on the same planet (so it sits above this one).
     */
    public record OrderSpec(OrderType type, Where where, Timing timing, int mustStayBelow) {
        public static OrderSpec of(OrderType type, Where where, Timing timing) {
            return new OrderSpec(type, where, timing, -1);
        }
    }

    public Play {
        orders = List.copyOf(orders);
        rules = List.copyOf(rules);
    }
}
