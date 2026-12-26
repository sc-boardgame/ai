package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.api.RoundPlan;
import ai.strategist.seat.PlanSeat;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What {@code /healthz} says about who planned the round; the manager shows it to the players. */
class PlannerStatusTest {

    private static PlanSeat.Chosen chosen(String why) {
        return new PlanSeat.Chosen(3, RoundPlan.empty(), "", why, List.of(), Duration.ofMillis(12_300), List.of());
    }

    @Test
    void saysWhoPlannedAndWhyItWasNotClaude() {
        assertEquals("null", Main.planner(null));
        assertEquals("{\"round\":3,\"claude\":true,\"why\":\"\",\"seconds\":12}", Main.planner(chosen("")));
        assertEquals("{\"round\":3,\"claude\":false,\"why\":\"no \\\"credit\\\"\",\"seconds\":12}", Main.planner(chosen("no \"credit\"")));
    }
}
