package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class MainTest {

    /** Only a process that ends is started again, and the health server would keep it up. */
    @Test
    void aBrainThatFailsExits() throws Exception {
        ProcessBuilder brain = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), "ai.app.Main").redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        brain.environment().putAll(Map.of("SC_BASE", "http://127.0.0.1:1", "SC_SEAT", "player1", "SC_TOKEN", "token",
                "SC_WAIT_FOR_GAME", "0", "SC_HEALTH_PORT", "18097"));
        Process process = brain.start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "it is still up");
            assertEquals(1, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }
}
