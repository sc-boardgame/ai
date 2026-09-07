package ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** S1 done-when: the schemas round-trip through JSON and the schema file matches the record. */
class JsonRoundTripTest {

    @Test
    void reportRoundTrips() {
        SituationReport report = Fixtures.report();
        String json = Json.write(report);
        assertEquals(report, Json.read(json, SituationReport.class));
        assertTrue(json.contains("\"callKind\":\"deep\""), json);
        assertTrue(json.contains("\"priority\":\"background\""), json);
    }

    @Test
    void reportWithLastPlanRoundTrips() {
        SituationReport base = Fixtures.report();
        SituationReport report = new SituationReport(base.gameId(), base.seat(), base.seq(), CallKind.DRAFT, Priority.URGENT,
                8000, base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), Optional.of(Fixtures.wirePlan()),
                "Last round the expansion fell.",
                List.of(new SituationReport.Deviation(SituationReport.Deviation.Kind.ILLEGAL, "BUILD pridewater",
                        "no friendly presence (PLAN-BG-040)")),
                base.budget(), "player2 placed on tarsonis", base.universe(), base.assumptions());
        assertEquals(report, Json.read(Json.write(report), SituationReport.class));
    }

    @Test
    void planRoundTrips() {
        Plan plan = Fixtures.wirePlan();
        assertEquals(plan, Json.read(Json.write(plan), Plan.class));
        RoundPlan body = Fixtures.plan();
        assertEquals(body, Json.read(Json.write(body), RoundPlan.class));
    }

    @Test
    void unknownPropertiesAreRefused() {
        String json = Json.write(Fixtures.plan()).replaceFirst("\\{", "{\"bogus\":1,");
        assertThrows(IllegalArgumentException.class, () -> Json.read(json, RoundPlan.class));
    }

    @Test
    void schemaPropertiesMatchTheRecordExactly() {
        JsonNode schema = PlanSchema.node();
        assertEquals("object", schema.get("type").asText());
        assertEquals(false, schema.get("additionalProperties").asBoolean(true));
        List<String> components = java.util.Arrays.stream(RoundPlan.class.getRecordComponents())
                .map(RecordComponent::getName).toList();
        List<String> properties = new java.util.ArrayList<>();
        schema.get("properties").fieldNames().forEachRemaining(properties::add);
        assertEquals(components, properties);
        List<String> required = new java.util.ArrayList<>();
        schema.get("required").forEach(n -> required.add(n.asText()));
        assertEquals(components, required);
        // Structured outputs need additionalProperties:false on every object and no free maps.
        assertEveryObjectIsClosed(schema, "$");
        // The enum vocabularies in the schema are the Java enums.
        assertEquals(names(TriggerKind.values()),
                enumValues(schema.at("/properties/contingencies/items/properties/trigger/properties/kind")));
        assertEquals(names(RoundPlan.Aggression.values()), enumValues(schema.at("/properties/aggression")));
        assertEquals(names(RoundPlan.PostureKind.values()),
                enumValues(schema.at("/properties/postures/items/properties/posture")));
        assertEquals(names(RoundPlan.RetreatPolicy.values()), enumValues(schema.at("/properties/retreatPolicy")));
        assertEquals(names(RoundPlan.OrderKind.values()), enumValues(schema.at("/properties/orders/items/properties/type")));
        assertEquals(names(RoundPlan.StackPreference.values()),
                enumValues(schema.at("/properties/orders/items/properties/stackPreference")));
    }

    @Test
    void aFixturePlanValidatesAgainstTheSchemaShape() {
        // Every property the record writes is declared by the schema (a cheap structural check;
        // the model side enforces the schema itself).
        JsonNode plan = Json.read(Json.write(Fixtures.plan()), JsonNode.class);
        assertDeclared(plan, PlanSchema.node(), "$");
    }

    private static void assertEveryObjectIsClosed(JsonNode node, String path) {
        if (node.has("type") && node.get("type").asText().equals("object")) {
            assertTrue(node.has("additionalProperties") && !node.get("additionalProperties").asBoolean(true),
                    path + " must declare additionalProperties:false");
            assertTrue(node.has("required"), path + " must list required");
            node.get("properties").properties().forEach(e -> assertEveryObjectIsClosed(e.getValue(), path + "." + e.getKey()));
        } else if (node.has("items")) {
            assertEveryObjectIsClosed(node.get("items"), path + "[]");
        }
    }

    private static void assertDeclared(JsonNode value, JsonNode schema, String path) {
        if (value.isObject()) {
            value.properties().forEach(e -> {
                JsonNode sub = schema.get("properties").get(e.getKey());
                assertTrue(sub != null, path + "." + e.getKey() + " not in schema");
                assertDeclared(e.getValue(), sub, path + "." + e.getKey());
            });
        } else if (value.isArray()) {
            value.forEach(item -> assertDeclared(item, schema.get("items"), path + "[]"));
        }
    }

    private static List<String> names(Enum<?>[] values) {
        return java.util.Arrays.stream(values).map(Enum::name).toList();
    }

    private static List<String> enumValues(JsonNode node) {
        List<String> out = new java.util.ArrayList<>();
        node.get("enum").forEach(n -> out.add(n.asText()));
        return out;
    }
}
