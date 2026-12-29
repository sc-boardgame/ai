package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TurnClockTest {

    private long now = 1;
    private final TurnClock clock = new TurnClock("two", () -> now);

    private void clocks(String turn, String left, int limitSeconds, int extensions) throws Exception {
        clock.update(new ObjectMapper().readTree("""
                {"turn":%s,"seats":[{"player":"one","leftMs":1,"limitMs":1,"extensions":0},
                 {"player":"two","leftMs":%s,"limitMs":%d,"extensions":%d}]}""".formatted(turn, left, limitSeconds * 1000, extensions)));
    }

    private void pass(int seconds) {
        now += Duration.ofSeconds(seconds).toNanos();
    }

    private static Optional<Duration> seconds(int s) {
        return Optional.of(Duration.ofSeconds(s));
    }

    @Test
    void withoutATurnTimerThereIsNoLimit() throws Exception {
        assertEquals(Optional.empty(), clock.toThink());
        clocks("null", "null", 0, 0);
        assertEquals(Optional.empty(), clock.toThink());
        assertFalse(clock.hurries());
        clock.moved();
        assertEquals(Duration.ZERO, clock.unsettled());
    }

    @Test
    void timeToThinkIsWhatIsLeftWithoutThePartForTheMoves() throws Exception {
        clocks("{}", "180000", 180, 0);
        assertEquals(seconds(165), clock.toThink());
        pass(100);
        assertEquals(seconds(65), clock.toThink());
        assertFalse(clock.hurries());
        pass(70);
        assertEquals(seconds(0), clock.toThink());
        assertTrue(clock.hurries());

        clocks("{}", "15000", 15, 0);
        assertEquals(seconds(10), clock.toThink());
    }

    @Test
    void extensionsAreTimeToThinkToo() throws Exception {
        clocks("{}", "15000", 15, 2);
        assertEquals(seconds(40), clock.toThink());
    }

    @Test
    void aClockThatStandsStillIsFullWhenItStarts() throws Exception {
        clocks("{}", "null", 30, 0);
        pass(100);
        assertEquals(seconds(20), clock.toThink());
    }

    @Test
    void theClocksNeedAMomentToSeeAMove() throws Exception {
        clocks("{}", "30000", 30, 0);
        assertEquals(Duration.ZERO, clock.unsettled());
        clock.moved();
        assertEquals(Duration.ofMillis(400), clock.unsettled());
        pass(1);
        assertEquals(Duration.ZERO, clock.unsettled());
    }
}
