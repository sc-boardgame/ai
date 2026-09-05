package ai.sim;

import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.DecisionRng;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.Faction;
import engine.state.CardId;
import engine.state.PlayerId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Computes the tech value table of docs/architecture.md §6.5 offline: for each faction, the win rate
 * of a reflex seat pinned to that faction that buys a given technology first, minus the same seat's
 * baseline win rate, over arena games against sampled-profile reflex opponents. Prints the JSON
 * {@code ai.brain.eval.TechValues} loads. Usage: {@code techvalue [gamesPerTech] [--seed S]}.
 */
public final class TechValueMain {

    private TechValueMain() {
    }

    public static void main(String[] args) {
        int games = 24;
        long seed = 77_000;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--seed")) {
                seed = Long.parseLong(args[++i]);
            } else {
                games = Integer.parseInt(args[i]);
            }
        }
        Arena arena = new Arena();
        Catalog catalog = arena.catalog();
        StringBuilder out = new StringBuilder("{\n");
        Faction[] factions = Faction.values();
        for (int f = 0; f < factions.length; f++) {
            Faction faction = factions[f];
            TreeSet<String> techs = new TreeSet<>();
            for (CardId id : catalog.factionCardPool().get(faction)) {
                if (catalog.cards().get(id) instanceof CardDef.TechnologyCard t
                        && t.availability().reachableUnder(false)) {
                    techs.add(t.techName());
                }
            }
            double baseline = winRate(arena, faction, List.of(), games, seed);
            Map<String, Double> values = new TreeMap<>();
            for (String tech : techs) {
                values.put(tech, winRate(arena, faction, List.of(tech), games, seed) - baseline);
            }
            out.append("  \"").append(faction.name()).append("\": {");
            boolean first = true;
            for (Map.Entry<String, Double> e : values.entrySet()) {
                out.append(first ? " " : ", ").append('"').append(e.getKey()).append("\": ").append(String.format("%.3f", e.getValue()));
                first = false;
            }
            out.append(" }").append(f == factions.length - 1 ? "\n" : ",\n");
            System.err.printf("%s baseline %.2f, %d techs%n", faction, baseline, techs.size());
        }
        out.append("}\n");
        System.out.print(out);
    }

    /** Win rate of the pinned seat (seat one, alternating with the ladder) over {@code games} seeds. */
    static double winRate(Arena arena, Faction faction, List<String> techPath, int games, long seed) {
        Arena.BotFactory subject = new Arena.BotFactory() {
            @Override
            public Bot create(PlayerId seat, Catalog catalog, long gameSeed) {
                return new ReflexBot(seat, catalog, PolicyProfile.DEFAULT.withFactionAndTechPath(faction, techPath), gameSeed,
                        new ai.playbook.PlaybookOrderPlanner());
            }

            @Override
            public String name() {
                return "subject";
            }
        };
        Arena.BotFactory opponent = new Arena.BotFactory() {
            @Override
            public Bot create(PlayerId seat, Catalog catalog, long gameSeed) {
                return new ReflexBot(seat, catalog, PolicyProfile.random(DecisionRng.of(gameSeed, seat, -2)), gameSeed,
                        new ai.playbook.PlaybookOrderPlanner());
            }

            @Override
            public String name() {
                return "opponent";
            }
        };
        Ladder.Result r = new Ladder(arena).run(subject, opponent, games, seed, false, 2);
        return r.winRateA();
    }
}
