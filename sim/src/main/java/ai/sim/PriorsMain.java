package ai.sim;

import ai.brain.belief.OrderPriors;
import engine.command.Command;
import engine.query.OrderPlacementQuery;
import engine.state.OrderType;
import java.util.EnumMap;
import java.util.Map;

/**
 * Learns the order-placement priors of docs/architecture.md §5.5 from arena games, which see the
 * full state: every accepted {@code PlaceOrder} is counted by its owner's context on that planet
 * (base / units / adjacent) and type, and the normalised table is printed as the JSON
 * {@code ai.brain.belief.OrderPriors} loads. Usage: {@code priors [games] [--bw] [--seed S]}.
 */
public final class PriorsMain {

    private PriorsMain() {
    }

    public static void main(String[] args) {
        int games = 100;
        boolean broodWar = false;
        long seed = 42_000;
        int positional = 0;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--bw" -> broodWar = true;
                case "--seed" -> seed = Long.parseLong(args[++i]);
                default -> {
                    if (positional++ == 0) {
                        games = Integer.parseInt(args[i]);
                    }
                }
            }
        }
        Map<OrderPriors.Context, Map<OrderType, Integer>> counts = new EnumMap<>(OrderPriors.Context.class);
        for (OrderPriors.Context c : OrderPriors.Context.values()) {
            counts.put(c, new EnumMap<>(OrderType.class));
        }
        Arena arena = new Arena();
        for (int g = 0; g < games; g++) {
            Arena.Config config = Arena.Config.twoPlayer(seed + g, broodWar);
            Arena.BotFactory a = ReflexFactory.randomProfile();
            arena.play(config, s -> a, (round, state) -> { }, (seat, before, command) -> {
                if (command instanceof Command.PlaceOrder place) {
                    boolean base = OrderPlacementQuery.hasFriendlyBase(before, seat, place.planet());
                    boolean units = OrderPlacementQuery.hasFriendlyUnit(before, seat, place.planet());
                    synchronized (counts) {
                        counts.get(OrderPriors.contextOf(base, units)).merge(place.type(), 1, Integer::sum);
                    }
                }
            });
        }
        StringBuilder out = new StringBuilder("{\n");
        for (OrderPriors.Context c : OrderPriors.Context.values()) {
            Map<OrderType, Integer> row = counts.get(c);
            double total = row.values().stream().mapToInt(Integer::intValue).sum();
            out.append("  \"").append(c.name()).append("\": {");
            boolean first = true;
            for (OrderType t : OrderType.values()) {
                double p = total == 0 ? 0 : row.getOrDefault(t, 0) / total;
                out.append(first ? " " : ", ").append('"').append(t.name()).append("\": ").append(String.format("%.3f", p));
                first = false;
            }
            out.append(" }").append(c == OrderPriors.Context.ADJACENT ? "\n" : ",\n");
        }
        out.append("}\n");
        System.out.print(out);
    }
}
