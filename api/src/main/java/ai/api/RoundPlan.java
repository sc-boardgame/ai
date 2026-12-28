package ai.api;

import java.util.List;

/**
 * One round's plan (docs/architecture.md §5.6): a goal and the four orders that reach it, listed in
 * the order they should be <em>executed</em>, each with the exact unit moves or purchases it is
 * for. The fast layers derive the token placement from it (the last to execute is placed first,
 * {@code PLAN-BG-080}) and carry the moves and purchases out as written, so an order never loses
 * its purpose between planning and execution.
 *
 * <p>This record's components are, one to one, the properties of {@code plan-schema.json}
 * ({@link PlanSchema}); a test pins the two together.
 */
public record RoundPlan(String goal, List<Order> orders, String notes) {

    /** {@code fromArea}, {@code toArea} or {@code area}: the fast layers choose. */
    public static final int ANY_AREA = -1;

    public RoundPlan {
        goal = goal == null ? "" : goal;
        orders = orders == null ? List.of() : List.copyOf(orders);
        notes = notes == null ? "" : notes;
    }

    public static RoundPlan empty() {
        return new RoundPlan("", List.of(), "");
    }

    /** One order: {@code reason} is what the others may hear about it once it is open; {@code moves} belong to a Mobilize (none: a reserve, decided when it executes) or a Defend, {@code buys} to a Build or a Research. */
    public record Order(OrderKind type, String planet, String purpose, String reason, List<Move> moves, List<Buy> buys) {
        public Order {
            purpose = purpose == null ? "" : purpose;
            reason = reason == null ? "" : reason;
            moves = moves == null ? List.of() : List.copyOf(moves);
            buys = buys == null ? List.of() : List.copyOf(buys);
        }

        public Order(OrderKind type, String planet, String purpose, List<Move> moves, List<Buy> buys) {
            this(type, planet, purpose, "", moves, buys);
        }
    }

    /** {@code count} units of one type from an area of {@code from} into {@code toArea} of the order's planet. */
    public record Move(String unit, int count, String from, int fromArea, int toArea) {
        public Move {
            from = from == null ? "" : from;
        }
    }

    /**
     * One purchase: {@code worker}, {@code transport} (to {@code toPlanet}), {@code base}, or a
     * unit, building, module or technology by name. {@code area} places a unit or base.
     */
    public record Buy(String item, int count, int area, String toPlanet) {
        public Buy {
            toPlanet = toPlanet == null ? "" : toPlanet;
        }
    }

    /**
     * {@code DEFEND} is Brood War's own (DEF-BW-010): it takes one of the round's four placements and
     * happens at once, in the Planning Phase. Its first move's {@code toArea} is the area that gets
     * the guard token; a move with {@code count} 0 brings nobody.
     */
    public enum OrderKind { BUILD, MOBILIZE, RESEARCH, DEFEND }
}
