package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.api.CallKind;
import ai.strategist.seat.PlanSeat;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** What {@code /healthz} says about who thinks for the seat; the manager shows it to the players. */
class PlannerStatusTest {

    private static PlanSeat.Thought thought(int round, String why, int ms) {
        return new PlanSeat.Thought(round, CallKind.REVISE, "", "", why.isEmpty(), why, Duration.ofMillis(ms));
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
        assertEquals("{\"round\":3,\"claude\":true,\"why\":\"\",\"seconds\":12,\"thoughts\":2}",
                Main.planner(after(thought(3, "", 12_300), thought(3, "", 2_000))));
        assertEquals("{\"round\":3,\"claude\":false,\"why\":\"no \\\"credit\\\"\",\"seconds\":12,\"thoughts\":1}",
                Main.planner(after(thought(3, "", 12_300), thought(3, "no \"credit\"", 900))));
    }

    @Test
    void everyRoundCountsAnew() {
        assertEquals("{\"round\":4,\"claude\":true,\"why\":\"\",\"seconds\":2,\"thoughts\":1}",
                Main.planner(after(thought(3, "", 12_300), thought(4, "", 2_000))));
    }
}
