package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * docs/architecture.md §7.2: a seat filled while its game is still being provisioned waits for the
 * game server instead of crash-looping, and a seat that is misconfigured still fails at once.
 */
class StartupTest {

    /** A clock and a sleeper that agree, so the budget is spent by sleeping rather than by waiting. */
    private static final class FakeTime implements Startup.Sleeper {
        long nanos;
        final List<Long> slept = new ArrayList<>();

        long now() {
            return nanos;
        }

        @Override
        public void sleep(long millis) {
            slept.add(millis);
            nanos += Duration.ofMillis(millis).toNanos();
        }
    }

    @Test
    void succeedsWithoutSleepingWhenTheGameAnswersStraightAway() throws Exception {
        FakeTime time = new FakeTime();
        List<String> log = new ArrayList<>();
        int[] calls = {0};

        Startup.awaitGame(() -> calls[0]++, Duration.ofSeconds(600), time::now, time, log::add);

        assertEquals(1, calls[0]);
        assertEquals(List.of(), time.slept);
        // Nothing to explain when nothing went wrong.
        assertEquals(List.of(), log);
    }

    @Test
    void keepsRetryingARefusedConnectionUntilTheGameServerIsUp() throws Exception {
        FakeTime time = new FakeTime();
        List<String> log = new ArrayList<>();
        int[] calls = {0};

        Startup.awaitGame(() -> {
            if (++calls[0] < 5) throw new ConnectException("Connection refused");
        }, Duration.ofSeconds(600), time::now, time, log::add);

        assertEquals(5, calls[0]);
        assertEquals(List.of(500L, 1000L, 2000L, 4000L), time.slept);
        assertEquals(2, log.size());
        assertTrue(log.get(0).contains("not answering yet"), log.get(0));
        assertTrue(log.get(1).contains("attempt 5"), log.get(1));
    }

    @Test
    void backsOffNoFurtherThanTheCeiling() throws Exception {
        FakeTime time = new FakeTime();
        int[] calls = {0};

        Startup.awaitGame(() -> {
            if (++calls[0] < 12) throw new ConnectException("Connection refused");
        }, Duration.ofSeconds(600), time::now, time, s -> { });

        assertEquals(Startup.MAX_RETRY_MILLIS, time.slept.get(time.slept.size() - 1));
        assertTrue(time.slept.stream().allMatch(ms -> ms <= Startup.MAX_RETRY_MILLIS));
    }

    @Test
    void givesUpWhenTheBudgetIsSpent() {
        FakeTime time = new FakeTime();
        ConnectException refused = new ConnectException("Connection refused");
        int[] calls = {0};

        IOException thrown = assertThrows(IOException.class, () -> Startup.awaitGame(() -> {
            calls[0]++;
            throw refused;
        }, Duration.ofSeconds(10), time::now, time, s -> { }));

        // The last failure is not swallowed: it is what says why the pod is dead.
        assertSame(refused, thrown.getCause());
        assertTrue(thrown.getMessage().contains("did not answer within 10s"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains(calls[0] + " attempts"), thrown.getMessage());
        // And the wait really was bounded by the budget rather than by the attempt count.
        assertTrue(time.slept.stream().mapToLong(Long::longValue).sum() <= 10_100L);
    }

    @Test
    void aZeroBudgetIsOneAttempt() {
        FakeTime time = new FakeTime();
        int[] calls = {0};

        assertThrows(IOException.class, () -> Startup.awaitGame(() -> {
            calls[0]++;
            throw new ConnectException("Connection refused");
        }, Duration.ZERO, time::now, time, s -> { }));

        assertEquals(1, calls[0]);
        assertEquals(List.of(), time.slept);
    }

    @Test
    void doesNotRetryASeatThatIsRefusedRatherThanUnreachable() {
        FakeTime time = new FakeTime();
        int[] calls = {0};

        // A refused token and a seat outside the roster are IllegalStateException from SeatClient:
        // permanent, so waiting only hides them.
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> Startup.awaitGame(() -> {
            calls[0]++;
            throw new IllegalStateException("seat token refused for api/meta (401)");
        }, Duration.ofSeconds(600), time::now, time, s -> { }));

        assertEquals(1, calls[0]);
        assertEquals("seat token refused for api/meta (401)", thrown.getMessage());
        assertEquals(List.of(), time.slept);
    }

    @Test
    void theWaitIsTenMinutesUnlessTheDeploymentSaysOtherwise() {
        assertEquals(Duration.ofMinutes(10), Main.waitForGame(Map.of()));
        assertEquals(Duration.ofMinutes(10), Main.waitForGame(Map.of("SC_WAIT_FOR_GAME", "  ")));
        assertEquals(Duration.ofSeconds(45), Main.waitForGame(Map.of("SC_WAIT_FOR_GAME", "45")));
        // 0 is the old behaviour, kept reachable for a deployment that would rather fail fast.
        assertEquals(Duration.ZERO, Main.waitForGame(Map.of("SC_WAIT_FOR_GAME", "0")));
        assertFalse(Main.waitForGame(Map.of("SC_WAIT_FOR_GAME", "45")).isNegative());
    }
}
