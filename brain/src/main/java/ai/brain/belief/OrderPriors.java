package ai.brain.belief;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import engine.state.OrderType;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.Map;

/**
 * The placement prior {@code P(type | planet context)} of docs/architecture.md §5.5/§6.6, as data.
 * Contexts: {@code BASE} (the owner has a base on the planet), {@code UNITS} (units but no base),
 * {@code ADJACENT} (no presence; placed by adjacency). The bundled table is learned from arena
 * games by {@code ai.sim.PriorsMain} (which sees full state) and refreshed by re-running it. Within
 * a game the table is blended with what each player has actually revealed so far
 * ({@link OpponentOrderHabits}, {@link #weight(Context, OrderType, Map, double)}).
 */
public record OrderPriors(Map<Context, Map<OrderType, Double>> table) {

    public enum Context {
        BASE, UNITS, ADJACENT
    }

    private static final String RESOURCE = "/ai/brain/belief/order-priors.json";

    /** The table bundled with the brain. */
    public static OrderPriors bundled() {
        try (InputStream in = OrderPriors.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return uniform();
            }
            return fromJson(new ObjectMapper().readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static OrderPriors fromJson(JsonNode node) {
        Map<Context, Map<OrderType, Double>> table = new EnumMap<>(Context.class);
        for (Context c : Context.values()) {
            Map<OrderType, Double> row = new EnumMap<>(OrderType.class);
            JsonNode r = node.get(c.name());
            for (OrderType t : OrderType.values()) {
                row.put(t, r != null && r.has(t.name()) ? r.get(t.name()).asDouble() : 0.0);
            }
            table.put(c, row);
        }
        return new OrderPriors(table);
    }

    public static OrderPriors uniform() {
        Map<Context, Map<OrderType, Double>> table = new EnumMap<>(Context.class);
        for (Context c : Context.values()) {
            Map<OrderType, Double> row = new EnumMap<>(OrderType.class);
            row.put(OrderType.BUILD, 1.0);
            row.put(OrderType.MOBILIZE, 1.0);
            row.put(OrderType.RESEARCH, 1.0);
            row.put(OrderType.STAR, 0.0);
            table.put(c, row);
        }
        return new OrderPriors(table);
    }

    public double weight(Context context, OrderType type) {
        return table.getOrDefault(context, Map.of()).getOrDefault(type, 0.0);
    }

    /**
     * The table's prior for {@code context}, pulled toward what one player has actually revealed
     * this game ({@link OpponentOrderHabits}): a Dirichlet-style blend
     * {@code (pseudoCount × P(type | context) + observed(type)) / (pseudoCount + observed(all))},
     * where {@code P} is the table's row normalised over the three placeable types. With nothing
     * observed this is exactly the table; after {@code pseudoCount} reveals the player's own
     * frequencies weigh as much as the table does, and from then on more. A type the player
     * has never revealed keeps the table's share of the prior, so a habit is never mistaken for
     * a rule.
     */
    public double weight(Context context, OrderType type, Map<OrderType, Integer> observed, double pseudoCount) {
        double rowTotal = 0;
        for (OrderType t : PLACEABLE) {
            rowTotal += weight(context, t);
        }
        double prior = rowTotal <= 0 ? 1.0 / PLACEABLE.length : weight(context, type) / rowTotal;
        int seen = 0;
        for (OrderType t : PLACEABLE) {
            seen += Math.max(0, observed.getOrDefault(t, 0));
        }
        return (pseudoCount * prior + Math.max(0, observed.getOrDefault(type, 0))) / (pseudoCount + seen);
    }

    /** How many reveals it takes before a player's own habits weigh as much as the learned table. */
    public static final double DEFAULT_PSEUDO_COUNT = 6.0;

    private static final OrderType[] PLACEABLE = {OrderType.BUILD, OrderType.MOBILIZE, OrderType.RESEARCH};

    public static Context contextOf(boolean base, boolean units) {
        return base ? Context.BASE : units ? Context.UNITS : Context.ADJACENT;
    }
}
