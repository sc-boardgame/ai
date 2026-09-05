package ai.strategist.context;

import engine.catalog.Faction;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The curated strategy guide (docs/architecture.md §5.6.3): Markdown under
 * {@code strategist/src/main/resources/knowledge/} — the general principles and one section per
 * faction, each item tagged with the rule ids it exploits. The part of the system a strong player
 * improves without touching code.
 */
public final class KnowledgeBase {

    private static final Pattern PERSONA = Pattern.compile("^Persona: (.*)$", Pattern.MULTILINE);

    private KnowledgeBase() {
    }

    public static String general() {
        return resource("general.md");
    }

    public static String faction(Faction faction) {
        return resource(faction.name().toLowerCase() + ".md");
    }

    /** The faction's persona line, for the prompt's preamble (docs/architecture.md §5.6 "personality"). */
    public static String persona(Faction faction) {
        Matcher m = PERSONA.matcher(faction(faction));
        return m.find() ? m.group(1).trim() : faction.name();
    }

    /** The engine's rules text as copied into this module's resources at build time. */
    public static String rulesMarkdown() {
        return resource("../rules.md");
    }

    private static String resource(String name) {
        String path = "/knowledge/" + name;
        if (name.startsWith("../")) {
            path = "/" + name.substring(3);
        }
        try (InputStream in = KnowledgeBase.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
