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
 * games by {@code ai.sim.PriorsMain} (which sees full state) and refreshed by re-running it.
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

    public static Context contextOf(boolean base, boolean units) {
        return base ? Context.BASE : units ? Context.UNITS : Context.ADJACENT;
    }
}
