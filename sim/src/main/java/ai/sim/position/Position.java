package ai.sim.position;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import engine.command.Command;
import engine.state.Frame;
import engine.state.GameState;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * A position test (docs/architecture.md §5.9, §5.13; implementation plan T8): a reproducible game
 * position — a seed, a ruleset, a frame to stop at and a command cap — the seat to decide for, the
 * bot tier, and what the decision must look like (command kind, and optionally order type, planet,
 * provider prefix, play-instance prefix). Serialised as JSON under {@code positions/}.
 */
public record Position(String name, long seed, boolean broodWar, String until, int stopAt, String seat, String bot,
                       Expectation expect) {

    public record Expectation(String kind, Optional<String> type, Optional<String> planet, Optional<String> provider,
                              Optional<String> playInstance) {

        public boolean matches(Command command, String provider, Optional<String> playInstance) {
            if (!command.getClass().getSimpleName().equals(kind)) {
                return false;
            }
            if (type.isPresent() && !(command instanceof Command.PlaceOrder p && p.type().name().equals(type.get()))) {
                return false;
            }
            if (planet.isPresent() && !(command instanceof Command.PlaceOrder p && p.planet().name().equals(planet.get()))) {
                return false;
            }
            if (this.provider.isPresent() && !provider.startsWith(this.provider.get())) {
                return false;
            }
            return this.playInstance.isEmpty() || playInstance.map(i -> i.startsWith(this.playInstance.get())).orElse(false);
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The stop predicate: the named frame on top, or {@code NONE} for the command cap alone. */
    public Predicate<GameState> stop() {
        return switch (until) {
            case "PLANNING" -> s -> top(s, Frame.PlanningFrame.class);
            case "EXECUTION" -> s -> top(s, Frame.ExecutionFrame.class);
            case "BUILD" -> s -> top(s, Frame.BuildFrame.class);
            case "MOBILIZE" -> s -> top(s, Frame.MobilizeFrame.class);
            case "BATTLE" -> s -> top(s, Frame.BattleFrame.class);
            case "REGROUPING" -> s -> top(s, Frame.RegroupingFrame.class);
            default -> s -> false;
        };
    }

    private static boolean top(GameState s, Class<? extends Frame> frame) {
        return !s.flow().stack().isEmpty() && frame.isInstance(s.flow().stack().get(0));
    }

    public static Position fromJson(String json) {
        try {
            JsonNode n = MAPPER.readTree(json);
            JsonNode e = n.get("expect");
            return new Position(n.get("name").asText(), n.get("seed").asLong(), n.path("broodWar").asBoolean(false),
                    n.path("until").asText("NONE"), n.path("stopAt").asInt(Integer.MAX_VALUE), n.path("seat").asText("actor"),
                    n.path("bot").asText("reflex"),
                    new Expectation(e.get("kind").asText(), text(e, "type"), text(e, "planet"), text(e, "provider"),
                            text(e, "playInstance")));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static Optional<String> text(JsonNode e, String field) {
        return e.hasNonNull(field) ? Optional.of(e.get(field).asText()) : Optional.empty();
    }

    public String toJson() {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("name", name).put("seed", seed).put("broodWar", broodWar).put("until", until).put("stopAt", stopAt)
                .put("seat", seat).put("bot", bot);
        ObjectNode e = n.putObject("expect");
        e.put("kind", expect.kind());
        expect.type().ifPresent(t -> e.put("type", t));
        expect.planet().ifPresent(p -> e.put("planet", p));
        expect.provider().ifPresent(p -> e.put("provider", p));
        expect.playInstance().ifPresent(p -> e.put("playInstance", p));
        return n.toPrettyString();
    }
}
