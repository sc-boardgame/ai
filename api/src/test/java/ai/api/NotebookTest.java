package ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class NotebookTest {

    private static final Notebook.Note NOTE = new Notebook.Note(12, "playing-kerrigan", Notebook.Scope.BROOD_WAR, "Rush.", 2, 1, true, false);

    @Test
    void whatTheManagerSendsAndGetsRoundTrips() {
        Notebook notebook = new Notebook(List.of(NOTE));
        String json = Json.write(notebook);
        assertEquals("{\"notes\":[{\"id\":12,\"section\":\"playing-kerrigan\",\"ruleset\":\"BROOD_WAR\",\"text\":\"Rush.\",\"games\":2,\"against\":1,"
                + "\"pinned\":true,\"waiting\":false}]}", json);
        assertEquals(notebook, Json.read(json, Notebook.class));
        NoteChange merge = new NoteChange(NoteChange.Action.MERGE, 1, 2, "", Notebook.Scope.ANY, "Both.", "round 3");
        assertEquals("{\"action\":\"MERGE\",\"note\":1,\"other\":2,\"section\":\"\",\"ruleset\":\"ANY\",\"text\":\"Both.\",\"because\":\"round 3\"}", Json.write(merge));
        assertEquals(merge, Json.read(Json.write(merge), NoteChange.class));
    }

    @Test
    void aSeatSeesTheSectionsThatConcernIt() {
        assertEquals(List.of("opening", "economy", "battles", "cards", "winning", "playing-kerrigan", "against-mengsk", "against-raynor"),
                Notebook.sections("KERRIGAN", List.of("RAYNOR", "MENGSK", "RAYNOR")));
        assertEquals("Against Raynor", Notebook.title("against-raynor"));
        assertEquals(17, Notebook.allSections().size());
        assertEquals(List.of(NOTE), new Notebook(List.of(NOTE)).in("playing-kerrigan", true));
        assertEquals(List.of(), new Notebook(List.of(NOTE)).in("playing-kerrigan", false));
    }

    @Test
    void theSchemaOfALessonIsTheRecord() {
        JsonNode change = PlanSchema.node().at("/properties/lessons/items");
        List<String> components = Arrays.stream(NoteChange.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName).toList();
        assertEquals(components, names(change.get("properties").fieldNames()));
        assertEquals(components, texts(change.get("required")));
        assertEquals(Stream.of(NoteChange.Action.values()).map(Enum::name).toList(), texts(change.at("/properties/action/enum")));
        assertEquals(Stream.of(Notebook.Scope.values()).map(Enum::name).toList(), texts(change.at("/properties/ruleset/enum")));
        List<String> sections = texts(change.at("/properties/section/enum"));
        assertTrue(sections.containsAll(Notebook.allSections()), sections::toString);
    }

    private static List<String> names(java.util.Iterator<String> names) {
        List<String> out = new ArrayList<>();
        names.forEachRemaining(out::add);
        return out;
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }
}
