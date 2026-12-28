package ai.brain.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import engine.WireManifest;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The wire-manifest drift gate (docs/architecture.md §6.3, docs/implementation-plan.md D4).
 *
 * <p>The engine generates {@code docs/data/wire-manifest.json}: every sealed {@code Command},
 * {@code RedactedEvent} and {@code Rejection} kind with its record components in order. This
 * repository keeps its own pinned copy at {@code brain/src/test/resources/wire-manifest.json} —
 * the contract the router, {@code CommandKinds}, the reflex policies and the codec were written
 * against. When the engine on the classpath (the sibling checkout, or in CI the revision in
 * {@code .engine-ref}) generates something different, this test fails and names every kind that
 * appeared, vanished or changed shape: an engine bump is a visible failure here, never a runtime
 * surprise in a pod. Once the brain has caught up, copy the engine's manifest over the pinned one.
 */
class WireManifestGateTest {

    private static final Path PINNED_RESOURCE = Paths.get("wire-manifest.json");

    @Test
    void pinnedManifestMatchesTheEngineOnTheClasspath() {
        String generated = WireManifest.toJson();
        String pinned = pinned();
        if (!generated.equals(pinned)) {
            List<String> drift = diff(pinned, generated);
            throw new AssertionError("""
                    The engine's wire contract differs from the manifest this brain was written against.
                    Review the router (DecisionRouter), CommandKinds, the reflex policies and WireCodec for every
                    kind below, then copy <rulesEngine>/docs/data/wire-manifest.json over
                    brain/src/test/resources/wire-manifest.json to accept the new contract.
                    """ + String.join("\n", drift));
        }
    }

    @Test
    void engineCheckoutCommittedManifestIsFresh() {
        // The engine's own test guards this too; repeating it here means a stale sibling checkout
        // (engine sources ahead of its committed manifest) is reported by this build, in words.
        Optional<Path> engineFile = engineManifestFile();
        if (engineFile.isEmpty()) {
            return; // no sibling checkout on disk (a published engine jar); the pinned copy is the gate
        }
        String committed = read(engineFile.get()).replace("\r\n", "\n");
        assertEquals(WireManifest.toJson(), committed,
                "the rulesEngine checkout's docs/data/wire-manifest.json is stale for its own sources");
    }

    @Test
    void pinnedManifestCountsAreThoseTheBrainClassifies() {
        // CommandKinds and its test pin the command count; keep the manifest in step with it.
        String pinned = pinned();
        assertEquals(119, countIn(pinned, "commands"), "command kinds");
        assertTrue(countIn(pinned, "redactedEvents") > 0);
        assertTrue(countIn(pinned, "rejections") > 0);
    }

    /** Lines of the manifest present on one side only — every changed kind shows up twice, old and new. */
    static List<String> diff(String pinned, String generated) {
        List<String> before = List.of(pinned.split("\n"));
        List<String> after = List.of(generated.split("\n"));
        List<String> out = new ArrayList<>();
        for (String line : before) {
            if (line.contains("\"name\"") && !after.contains(line)) {
                out.add("- " + line.trim());
            }
        }
        for (String line : after) {
            if (line.contains("\"name\"") && !before.contains(line)) {
                out.add("+ " + line.trim());
            }
        }
        return out;
    }

    private static int countIn(String manifest, String group) {
        Matcher m = Pattern.compile("\"" + group + "\": \\[(.*?)\\n  \\]", Pattern.DOTALL).matcher(manifest);
        assertTrue(m.find(), group);
        return (int) m.group(1).lines().filter(l -> l.contains("\"name\"")).count();
    }

    private static String pinned() {
        try (InputStream in = WireManifestGateTest.class.getClassLoader().getResourceAsStream(PINNED_RESOURCE.toString())) {
            if (in == null) {
                throw new AssertionError("missing brain/src/test/resources/wire-manifest.json");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The sibling checkout, found by the same ancestor walk as settings.gradle.kts. */
    private static Optional<Path> engineManifestFile() {
        for (Path dir = Paths.get("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("rulesEngine").resolve("docs").resolve("data").resolve("wire-manifest.json");
            if (Files.exists(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
