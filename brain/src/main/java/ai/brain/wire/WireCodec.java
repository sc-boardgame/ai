package ai.brain.wire;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import engine.command.Command;
import engine.command.Rejection;
import engine.state.BattleSide;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.UnitLossCause;
import engine.view.PlayerView;
import engine.view.RedactedEvent;
import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.pcollections.HashTreePMap;
import org.pcollections.HashTreePSet;
import org.pcollections.PMap;
import org.pcollections.PSet;
import org.pcollections.PVector;
import org.pcollections.TreePVector;

/**
 * The brain's side of the server's JSON contract (server {@code docs/api-reference.md} §4): records
 * are objects keyed by component name, a record implementing a sealed interface carries
 * {@code "@kind"} (a top-level command carries {@code "@type"}), a single-scalar non-sealed record
 * (an id) is its bare scalar, enums are their names, {@code Optional} is the value or {@code null},
 * lists and sets are arrays, maps are arrays of {@code {"key","value"}} entries. Decoding is
 * generic and strict, like the server's, except that a {@link PlayerView} may carry unknown fields and
 * lack those in {@link #ABSENT_AS_EMPTY}: the bot and the server of one game can come from
 * different releases. It additionally reconstructs PCollections-typed components ({@code
 * PMap}/{@code PVector}/{@code PSet}) so a whole {@link PlayerView} round-trips.
 * The {@code wire-contract} module proves both directions against the server's own codec.
 */
public final class WireCodec {

    public static final String TYPE_KEY = "@type";
    public static final String KIND_KEY = "@kind";

    /**
     * The few engine record components that are documented as nullable rather than {@code Optional}
     * ({@code Type.component}); every other component still refuses a JSON {@code null}.
     * {@code PlayerView.eventDeckTopStage} is {@code null} once the Event deck is empty (rulesEngine #56).
     */
    private static final Set<String> NULLABLE_COMPONENTS = Set.of("PlayerView.eventDeckTopStage");

    /** Components a server on an older engine doesn't send yet; the bots play on without them. */
    private static final Set<String> ABSENT_AS_EMPTY =
            Set.of("PlayerView.unusedOrders", "PlayerView.unusedSpecialOrders", "GameState.forfeited",
                    "GameState.undoPoints", "PlayerView.undoableMoves", "SetupFrame.choosingFactionLast",
                    "GainUnitsChoice.destroyed", "BattleFrame.losses", "Skirmish.revealedFinalAttack", "UnitDestroyed.cause",
                    "BuildFrame.workersAndTransportsBuilt", "PlayerView.endingOrderDrawsEventCard",
                    "Skirmish.eligibleReinforcements");

    /** Components left out while empty, because a server on an older engine refuses them. */
    private static final Set<String> EMPTY_AS_ABSENT = Set.of("GainUnitsChoice.destroyed");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private WireCodec() {
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /** Thrown for any malformed input; never a partial value. */
    public static final class WireError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public WireError(String message) {
            super(message);
        }

        public WireError(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // --- the envelopes a seat client meets --------------------------------------------------------

    /** {@code GET /api/view}: {@code {"apiVersion","seq","view"}}. */
    public record ViewSnapshot(long seq, PlayerView view) {
    }

    public static ViewSnapshot decodeViewEnvelope(JsonNode envelope) {
        require(envelope != null && envelope.isObject() && envelope.has("view") && envelope.has("seq"),
                "view envelope must carry seq and view");
        return new ViewSnapshot(envelope.get("seq").longValue(), (PlayerView) decode(PlayerView.class, envelope.get("view")));
    }

    /** {@code GET /api/legal-commands}: {@code {"apiVersion","commands":[...]}}. */
    public static List<Command> decodeLegalCommands(JsonNode envelope) {
        require(envelope != null && envelope.isObject() && envelope.get("commands") instanceof ArrayNode,
                "legal-commands envelope must carry a commands array");
        List<Command> out = new ArrayList<>();
        for (JsonNode c : envelope.get("commands")) {
            out.add(decodeCommand(c));
        }
        return out;
    }

    /** One SSE frame's data, or one entry of a {@code POST /api/commands} response: {@code {"seq","event"}}. */
    public record EventEnvelope(long seq, RedactedEvent event) {
    }

    public static EventEnvelope decodeEventEnvelope(JsonNode envelope) {
        require(envelope != null && envelope.isObject() && envelope.has("event"), "event envelope must carry an event");
        long seq = envelope.has("seq") ? envelope.get("seq").longValue() : -1;
        return new EventEnvelope(seq, (RedactedEvent) decode(RedactedEvent.class, envelope.get("event")));
    }

    /** A {@code 422} body: {@code {"apiVersion","rejection"}}. */
    public static Rejection decodeRejectionEnvelope(JsonNode envelope) {
        require(envelope != null && envelope.isObject() && envelope.has("rejection"), "rejection envelope must carry a rejection");
        return (Rejection) decode(Rejection.class, envelope.get("rejection"));
    }

    /** A command as {@code POST /api/commands} expects it: {@code {"@type": "<SimpleName>", …fields}}. */
    public static ObjectNode encodeCommand(Command command) {
        ObjectNode object = NODES.objectNode();
        object.put(TYPE_KEY, command.getClass().getSimpleName());
        for (RecordComponent component : command.getClass().getRecordComponents()) {
            object.set(component.getName(), encode(read(component, command)));
        }
        return object;
    }

    public static Command decodeCommand(JsonNode node) {
        require(node != null && node.isObject(), "a command must be a JSON object");
        JsonNode type = node.get(TYPE_KEY);
        require(type != null && type.isTextual(), "a command must carry a string @type");
        Class<?> variant = findVariant(Command.class, type.textValue());
        if (variant == null) {
            throw new WireError("unknown command type \"" + type.textValue() + "\"");
        }
        return (Command) decodeRecordObject(variant, node, TYPE_KEY);
    }

    // --- generic encode -----------------------------------------------------------------------------

    public static JsonNode encode(Object value) {
        if (value == null) {
            return NODES.nullNode();
        }
        if (value instanceof String s) {
            return NODES.textNode(s);
        }
        if (value instanceof Boolean b) {
            return NODES.booleanNode(b);
        }
        if (value instanceof Double || value instanceof Float) {
            return NODES.numberNode(((Number) value).doubleValue());
        }
        if (value instanceof Number n) {
            return NODES.numberNode(n.longValue());
        }
        if (value instanceof Character c) {
            return NODES.textNode(String.valueOf(c));
        }
        if (value instanceof Enum<?> e) {
            return NODES.textNode(e.name());
        }
        if (value instanceof Optional<?> optional) {
            return optional.isPresent() ? encode(optional.get()) : NODES.nullNode();
        }
        if (value instanceof Map<?, ?> map) {
            ArrayNode array = NODES.arrayNode();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                ObjectNode encoded = NODES.objectNode();
                encoded.set("key", encode(entry.getKey()));
                encoded.set("value", encode(entry.getValue()));
                array.add(encoded);
            }
            return array;
        }
        if (value instanceof Collection<?> collection) {
            ArrayNode array = NODES.arrayNode();
            for (Object element : collection) {
                array.add(encode(element));
            }
            return array;
        }
        Class<?> type = value.getClass();
        if (type.isRecord()) {
            if (isScalarUnwrap(type)) {
                return encode(read(type.getRecordComponents()[0], value));
            }
            ObjectNode object = NODES.objectNode();
            if (sealedKindOf(type) != null) {
                object.put(KIND_KEY, type.getSimpleName());
            }
            for (RecordComponent component : type.getRecordComponents()) {
                Object part = read(component, value);
                if (!(part instanceof Collection<?> c && c.isEmpty() && EMPTY_AS_ABSENT.contains(type.getSimpleName() + "." + component.getName()))) {
                    object.set(component.getName(), encode(part));
                }
            }
            return object;
        }
        throw new WireError("cannot encode a " + type.getName());
    }

    // --- generic decode -----------------------------------------------------------------------------

    public static Object decode(Type type, JsonNode node) {
        if (type instanceof ParameterizedType p) {
            return decodeParameterized(p, node);
        }
        if (type instanceof Class<?> c) {
            return decodeClass(c, node);
        }
        throw new WireError("unsupported type " + type);
    }

    private static Object decodeParameterized(ParameterizedType type, JsonNode node) {
        Class<?> raw = (Class<?>) type.getRawType();
        Type[] args = type.getActualTypeArguments();
        if (raw == Optional.class) {
            return (node == null || node.isNull()) ? Optional.empty() : Optional.of(decode(args[0], node));
        }
        if (Map.class.isAssignableFrom(raw)) {
            requireArray(node, raw);
            Map<Object, Object> map = new LinkedHashMap<>();
            for (JsonNode entry : node) {
                require(entry.isObject() && entry.has("key") && entry.has("value"),
                        "each " + raw.getSimpleName() + " entry must be a {key, value} object");
                map.put(decode(args[0], entry.get("key")), decode(args[1], entry.get("value")));
            }
            return PMap.class.isAssignableFrom(raw) ? HashTreePMap.from(map) : map;
        }
        if (Collection.class.isAssignableFrom(raw)) {
            requireArray(node, raw);
            List<Object> items = new ArrayList<>();
            for (JsonNode element : node) {
                items.add(decode(args[0], element));
            }
            if (PVector.class.isAssignableFrom(raw)) {
                return TreePVector.from(items);
            }
            if (PSet.class.isAssignableFrom(raw)) {
                return HashTreePSet.from(items);
            }
            return Set.class.isAssignableFrom(raw) ? new LinkedHashSet<>(items) : items;
        }
        throw new WireError("unsupported parameterized type " + raw.getName());
    }

    private static Object decodeClass(Class<?> type, JsonNode node) {
        if (type == String.class) {
            return requireText(node).textValue();
        }
        if (type == boolean.class || type == Boolean.class) {
            require(node.isBoolean(), "expected a boolean");
            return node.booleanValue();
        }
        if (type == int.class || type == Integer.class) {
            return requireNumber(node).intValue();
        }
        if (type == long.class || type == Long.class) {
            return requireNumber(node).longValue();
        }
        if (type == short.class || type == Short.class) {
            return (short) requireNumber(node).intValue();
        }
        if (type == byte.class || type == Byte.class) {
            return (byte) requireNumber(node).intValue();
        }
        if (type == double.class || type == Double.class) {
            return requireNumber(node).doubleValue();
        }
        if (type == float.class || type == Float.class) {
            return (float) requireNumber(node).doubleValue();
        }
        if (type == char.class || type == Character.class) {
            String text = requireText(node).textValue();
            require(text.length() == 1, "expected a single-character string");
            return text.charAt(0);
        }
        if (type.isEnum()) {
            String name = requireText(node).textValue();
            for (Object constant : type.getEnumConstants()) {
                if (((Enum<?>) constant).name().equals(name)) {
                    return constant;
                }
            }
            throw new WireError("\"" + name + "\" is not a " + type.getSimpleName());
        }
        if (type.isRecord()) {
            if (isScalarUnwrap(type)) {
                RecordComponent only = type.getRecordComponents()[0];
                return construct(type, new Object[] {decode(only.getGenericType(), node)});
            }
            return decodeRecordObject(type, node, sealedKindOf(type) != null ? KIND_KEY : null);
        }
        if (type.isSealed()) {
            require(node != null && node.isObject(), type.getSimpleName() + " must be an object carrying @kind");
            JsonNode kind = node.get(KIND_KEY);
            require(kind != null && kind.isTextual(), type.getSimpleName() + " must carry a string @kind");
            Class<?> variant = findVariant(type, kind.textValue());
            if (variant == null) {
                throw new WireError("unknown kind \"" + kind.textValue() + "\" for " + type.getSimpleName());
            }
            return decodeRecordObject(variant, node, KIND_KEY);
        }
        throw new WireError("cannot decode a " + type.getName());
    }

    /** Finds the record named {@code simpleName} under {@code sealed}, descending through nested sealed interfaces. */
    static Class<?> findVariant(Class<?> sealed, String simpleName) {
        Class<?>[] permitted = sealed.getPermittedSubclasses();
        if (permitted == null) {
            return null;
        }
        for (Class<?> variant : permitted) {
            if (variant.isRecord() && variant.getSimpleName().equals(simpleName)) {
                return variant;
            }
        }
        for (Class<?> variant : permitted) {
            if (variant.isSealed() && !variant.isRecord()) {
                Class<?> found = findVariant(variant, simpleName);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Object decodeRecordObject(Class<?> type, JsonNode node, String discriminator) {
        require(node != null && node.isObject(), type.getSimpleName() + " must be a JSON object");
        RecordComponent[] components = type.getRecordComponents();
        Set<String> allowed = new HashSet<>();
        for (RecordComponent component : components) {
            allowed.add(component.getName());
        }
        if (discriminator != null) {
            allowed.add(discriminator);
        }
        Iterator<String> present = node.fieldNames();
        while (present.hasNext()) {
            String field = present.next();
            // A newer server's view may carry more; a command goes back to the server, so it must be known whole.
            require(type == PlayerView.class || type == GameState.class || allowed.contains(field),
                    "unexpected field \"" + field + "\" for " + type.getSimpleName());
        }
        if (type == Frame.BattleFrame.class) {
            node = withWholeSplashCards(node);
        }
        Object[] args = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            JsonNode value = node.get(component.getName());
            boolean optional = component.getType() == Optional.class;
            if (value == null && ABSENT_AS_EMPTY.contains(type.getSimpleName() + "." + component.getName())) {
                args[i] = nothing(component.getType());
                continue;
            }
            if (value == null) {
                require(optional, "missing field \"" + component.getName() + "\" for " + type.getSimpleName());
                args[i] = Optional.empty();
                continue;
            }
            if (value.isNull() && !optional
                    && NULLABLE_COMPONENTS.contains(type.getSimpleName() + "." + component.getName())) {
                args[i] = null;
                continue;
            }
            require(!value.isNull() || optional,
                    "field \"" + component.getName() + "\" of " + type.getSimpleName() + " must not be null");
            args[i] = decode(component.getGenericType(), value);
        }
        return construct(type, args);
    }

    /**
     * A server on an older engine doesn't say whose a triggered splash card is, which is its side's
     * player's, nor which skirmish it is from, which only an offer to recharge it names.
     */
    private static JsonNode withWholeSplashCards(JsonNode battle) {
        JsonNode copy = battle.deepCopy();
        for (JsonNode splash : copy.path("triggeredSplash")) {
            if (splash instanceof ObjectNode card && "CardTriggered".equals(card.path(KIND_KEY).textValue())) {
                if (!card.has("owner")) {
                    card.set("owner", copy.get(BattleSide.ATTACKER.name().equals(card.path("side").textValue()) ? "attacker" : "defender"));
                }
                if (!card.has("skirmishIndex")) {
                    card.put("skirmishIndex", 0);
                }
            }
        }
        return copy;
    }

    private static Object nothing(Class<?> type) {
        if (type == int.class) {
            return 0;
        }
        if (type == UnitLossCause.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        return type == PSet.class ? HashTreePSet.empty() : type == PVector.class ? TreePVector.empty() : HashTreePMap.empty();
    }

    private static Object construct(Class<?> recordType, Object[] args) {
        RecordComponent[] components = recordType.getRecordComponents();
        Class<?>[] parameterTypes = new Class<?>[components.length];
        for (int i = 0; i < components.length; i++) {
            parameterTypes[i] = components[i].getType();
        }
        try {
            Constructor<?> canonical = recordType.getDeclaredConstructor(parameterTypes);
            canonical.setAccessible(true);
            return canonical.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new WireError("failed to construct " + recordType.getSimpleName(), e);
        }
    }

    // --- shape helpers, identical to the server's ---------------------------------------------------

    static boolean isScalarUnwrap(Class<?> recordType) {
        RecordComponent[] components = recordType.getRecordComponents();
        return components.length == 1 && sealedKindOf(recordType) == null && isScalar(components[0].getType());
    }

    static boolean isScalar(Class<?> type) {
        return type == String.class
                || type == int.class || type == Integer.class
                || type == long.class || type == Long.class
                || type == short.class || type == Short.class
                || type == byte.class || type == Byte.class
                || type == double.class || type == Double.class
                || type == float.class || type == Float.class
                || type == boolean.class || type == Boolean.class
                || type == char.class || type == Character.class;
    }

    static String sealedKindOf(Class<?> recordType) {
        for (Class<?> iface : recordType.getInterfaces()) {
            if (iface.isSealed()) {
                return recordType.getSimpleName();
            }
        }
        return null;
    }

    private static Object read(RecordComponent component, Object target) {
        try {
            return component.getAccessor().invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new WireError("failed to read component " + component.getName() + " of " + target.getClass(), e);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new WireError(message);
        }
    }

    private static void requireArray(JsonNode node, Class<?> raw) {
        require(node != null && node.isArray(), raw.getSimpleName() + " must be a JSON array");
    }

    private static JsonNode requireText(JsonNode node) {
        require(node != null && node.isTextual(), "expected a string");
        return node;
    }

    private static JsonNode requireNumber(JsonNode node) {
        require(node != null && node.isNumber(), "expected a number");
        return node;
    }
}
