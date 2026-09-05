package ai.brain.reflex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.seat.Candidate;
import ai.brain.seat.DecisionRng;
import engine.command.Command;
import engine.state.PlayerId;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChoiceTest {

    private static final PlayerId ME = new PlayerId("player1");
    private static final Command A = new Command.DeclineEventCards(ME);
    private static final Command B = new Command.DeclineBasePlacement(ME);

    @Test
    void temperatureZeroIsArgmax() {
        List<Candidate> cs = List.of(new Candidate(A, 1.0), new Candidate(B, 2.0));
        for (int seq = 0; seq < 50; seq++) {
            assertEquals(B, Choice.pick(cs, 0.0, DecisionRng.of(1, ME, seq)).command());
        }
    }

    @Test
    void positiveTemperatureSamplesBothSides() {
        List<Candidate> cs = List.of(new Candidate(A, 1.0), new Candidate(B, 1.5));
        int a = 0;
        for (int seq = 0; seq < 400; seq++) {
            if (Choice.pick(cs, 1.0, DecisionRng.of(1, ME, seq)).command().equals(A)) {
                a++;
            }
        }
        assertTrue(a > 60 && a < 340, "expected a mixed choice, got A " + a + " times of 400");
    }
}
