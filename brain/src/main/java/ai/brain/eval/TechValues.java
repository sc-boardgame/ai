package ai.brain.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import engine.catalog.Faction;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * The tech value table of docs/architecture.md §6.5: per faction, each technology's measured
 * worth — the win-rate delta of a reflex seat that buys it first, over arena games against
 * sampled-profile opponents — computed offline by {@code ai.sim.TechValueMain} and bundled as
 * {@code ai/brain/eval/tech-values.json}. The Research policy adds it to a purchase's score.
 */
public record TechValues(Map<Faction, Map<String, Double>> byFaction) {

    private static final String RESOURCE = "/ai/brain/eval/tech-values.json";
    private static final TechValues BUNDLED = load();

    public static TechValues bundled() {
        return BUNDLED;
    }

    private static TechValues load() {
        try (InputStream in = TechValues.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return new TechValues(new EnumMap<>(Faction.class));
            }
            return fromJson(new ObjectMapper().readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static TechValues fromJson(JsonNode node) {
        Map<Faction, Map<String, Double>> map = new EnumMap<>(Faction.class);
        for (Faction f : Faction.values()) {
            JsonNode row = node.get(f.name());
            Map<String, Double> techs = new HashMap<>();
            if (row != null) {
                Iterator<String> names = row.fieldNames();
                while (names.hasNext()) {
                    String name = names.next();
                    techs.put(name, row.get(name).asDouble());
                }
            }
            map.put(f, techs);
        }
        return new TechValues(map);
    }

    /** Win-rate delta in {@code [-1, 1]}; 0 when unmeasured. */
    public double value(Faction faction, String techName) {
        return byFaction.getOrDefault(faction, Map.of()).getOrDefault(techName, 0.0);
    }
}
