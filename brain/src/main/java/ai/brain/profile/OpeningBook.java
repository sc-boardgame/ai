package ai.brain.profile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import engine.catalog.Faction;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.Map;

/**
 * The opening book (docs/architecture.md §5.13 {@code SETUP_OPENING}, A2.5): per-faction weights the
 * setup policy applies when valuing planets and areas — conquest points, mineral and gas capacity,
 * unit limit of the base area, and how far starting forces spread. Data, bundled as
 * {@code ai/brain/profile/opening-book.json}.
 */
public record OpeningBook(Map<Faction, Weights> byFaction) {

    public record Weights(double conquest, double minerals, double gas, double unitLimit, double spread) {
        public static final Weights DEFAULT = new Weights(8, 1, 1, 1.5, 1);
    }

    private static final String RESOURCE = "/ai/brain/profile/opening-book.json";
    private static final OpeningBook BUNDLED = load();

    public static OpeningBook bundled() {
        return BUNDLED;
    }

    private static OpeningBook load() {
        try (InputStream in = OpeningBook.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return new OpeningBook(new EnumMap<>(Faction.class));
            }
            JsonNode node = new ObjectMapper().readTree(in);
            Map<Faction, Weights> map = new EnumMap<>(Faction.class);
            for (Faction f : Faction.values()) {
                JsonNode w = node.get(f.name());
                if (w != null) {
                    map.put(f, new Weights(w.get("conquest").asDouble(), w.get("minerals").asDouble(), w.get("gas").asDouble(),
                            w.get("unitLimit").asDouble(), w.get("spread").asDouble()));
                }
            }
            return new OpeningBook(map);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Weights forFaction(Faction faction) {
        return byFaction.getOrDefault(faction, Weights.DEFAULT);
    }
}
