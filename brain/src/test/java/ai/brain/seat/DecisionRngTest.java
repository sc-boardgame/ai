package ai.brain.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import engine.state.PlayerId;
import org.junit.jupiter.api.Test;

/** docs/architecture.md D6: non-LLM providers are deterministic given {@code (seed, seat, seq)}. */
class DecisionRngTest {

    @Test
    void sameInputsSameStream() {
        DecisionRng a = DecisionRng.of(42, new PlayerId("player1"), 7);
        DecisionRng b = DecisionRng.of(42, new PlayerId("player1"), 7);
        for (int i = 0; i < 20; i++) {
            assertEquals(a.nextInt(1000), b.nextInt(1000));
        }
    }

    @Test
    void differentSeatOrSeqDiffers() {
        DecisionRng a = DecisionRng.of(42, new PlayerId("player1"), 7);
        DecisionRng b = DecisionRng.of(42, new PlayerId("player2"), 7);
        DecisionRng c = DecisionRng.of(42, new PlayerId("player1"), 8);
        int x = a.nextInt(1_000_000);
        assertNotEquals(x, b.nextInt(1_000_000));
        assertNotEquals(x, c.nextInt(1_000_000));
    }
}
