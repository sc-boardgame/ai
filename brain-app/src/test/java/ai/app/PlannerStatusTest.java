package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.strategist.seat.PlanSeat;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** What {@code /healthz} says about who thinks for the seat; the manager shows it to the players. */
class PlannerStatusTest {

    private static PlanSeat.Thought thought(int round, String why, int ms) {
        return new PlanSeat.Thought(round, CallKind.REVISE, "", "", why.isEmpty(), why, Duration.ofMillis(ms), false);
    }

    private static Main.Thinking after(PlanSeat.Thought... thoughts) {
        Main.Thinking t = null;
        for (PlanSeat.Thought next : thoughts) {
            t = Main.Thinking.after(t, next);
        }
        return t;
    }

    @Test
    void saysWhetherClaudeThinksAndWhyNot() {
        assertEquals("null", Main.planner(null));
        assertEquals("{\"round\":3,\"claude\":true,\"why\":\"\",\"seconds\":12,\"thoughts\":2,\"absent\":false}",
                Main.planner(after(thought(3, "", 12_300), thought(3, "", 2_000))));
        assertEquals("{\"round\":3,\"claude\":false,\"why\":\"no \\\"credit\\\"\",\"seconds\":12,\"thoughts\":1,\"absent\":false}",
                Main.planner(after(thought(3, "", 12_300), thought(3, "no \"credit\"", 900))));
    }

    @Test
    void saysWhenTheSeatHasToDoWithoutClaude() {
        PlanSeat.Thought last = new PlanSeat.Thought(3, CallKind.REVISE, "", "", false, "no credit", Duration.ofSeconds(1), true);
        assertTrue(Main.planner(after(thought(3, "", 12_300), last)).endsWith("\"absent\":true}"));
    }

    /** The host plays too, and saw which order the plan had wrong and on which planet. */
    @Test
    void whatIsWrongWithAPlanIsNotShownToTheHost() {
        for (String why : new String[] {"its plan does not work", "its new plan does not work", "malformed plan"}) {
            String shown = Main.planner(after(thought(2, why + ": order 4 (DEFEND torus): a Defend needs moves\ninto one area", 39_400)));
            assertTrue(shown.contains("\"why\":\"" + why + "\""), shown);
        }
    }

    @Test
    void everyRoundCountsAnew() {
        assertEquals("{\"round\":4,\"claude\":true,\"why\":\"\",\"seconds\":2,\"thoughts\":1,\"absent\":false}",
                Main.planner(after(thought(3, "", 12_300), thought(4, "", 2_000))));
    }
}
