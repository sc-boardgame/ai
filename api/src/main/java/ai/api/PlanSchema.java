package ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The {@link RoundPlan} JSON schema ({@code ai/api/plan-schema.json}): the one document handed to
 * the model for structured output and used to shape what crosses {@code POST /v1/plans}
 * (docs/architecture.md §7.5 "The plan schema is the API schema"). Loaded once from the classpath.
 */
public final class PlanSchema {

    private static final String TEXT = load("plan-schema.json");
    private static final String CHOICE = load("choice-schema.json");
    private static final String REVIEW = load("review-schema.json");
    private static final String TALK = load("talk-schema.json");
    private static final JsonNode NODE = Json.read(TEXT, JsonNode.class);

    private PlanSchema() {
    }

    /** The schema, verbatim. */
    public static String text() {
        return TEXT;
    }

    /** The schema of the answer to a call of this kind. */
    public static String text(CallKind kind) {
        return kind == CallKind.CHOICE ? CHOICE : TEXT;
    }

    /** The schema of the answer to a {@link GameReview}. */
    public static String review() {
        return REVIEW;
    }

    /** The schema of the answer to a {@link TableTalk}. */
    public static String talk() {
        return TALK;
    }

    /** The schema as a JSON tree. */
    public static JsonNode node() {
        return NODE;
    }

    private static String load(String name) {
        try (InputStream in = PlanSchema.class.getResourceAsStream("/ai/api/" + name)) {
            if (in == null) {
                throw new IllegalStateException(name + " missing from the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
