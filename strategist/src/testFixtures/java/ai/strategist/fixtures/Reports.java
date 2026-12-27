package ai.strategist.fixtures;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Json;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import java.util.List;
import java.util.Optional;

/** Hand-built situation reports and plans shared by the strategist module's tests. */
public final class Reports {

    private Reports() {
    }

    public static SituationReport report(String seat, long seq, CallKind kind) {
        return new SituationReport(
                "game-1", seat, seq, kind, Priority.BACKGROUND, 30_000, "KERRIGAN", false,
                "Planning, cycle 1 of 4, you place next",
                "Tarsonis [tarsonis]\n  area 0 limit=3 cp=1 player1:zergling x2 base(player1)\n",
                "player1 KERRIGAN cp=2 workers=6/6 hand=4 bases=1\nplayer2 RAYNOR cp=1 workers=5/5 hand=6 bases=1\n",
                List.of(new SituationReport.CardText("c12", "Frenzy", "+2 attack for Zerglings")),
                List.of(),
                "threats: tarsonis 0; chau-sara 3",
                List.of(new SituationReport.Candidate("BUILD tarsonis", 12.5, "economy")),
                new SituationReport.ProfileSummary("CP_RACE", "BALANCED", "Kerrigan: ruthless"),
                Optional.empty(), new SituationReport.Budget(400_000, 0), "", SituationReport.Question.NONE,
                new SituationReport.Universe(
                        List.of(new SituationReport.PlanetInfo("tarsonis", "Tarsonis", 3, true),
                                new SituationReport.PlanetInfo("chau-sara", "Chau Sara", 2, true)),
                        List.of("player1", "player2"), List.of("RAYNOR"), 2, 1),
                new Assumptions(seq, 2, "CP_RACE", "h1", List.of()));
    }

    public static SituationReport report() {
        return report("player1", 42, CallKind.DEEP);
    }

    public static RoundPlan roundPlan() {
        return new RoundPlan("Found a base on Chau Sara.",
                List.of(new RoundPlan.Order(RoundPlan.OrderKind.MOBILIZE, "chau-sara", "land",
                                List.of(new RoundPlan.Move("zerg_zergling", 2, "tarsonis", 0, 1)), List.of()),
                        new RoundPlan.Order(RoundPlan.OrderKind.BUILD, "chau-sara", "found a base", List.of(),
                                List.of(new RoundPlan.Buy("base", 1, 1, "")))),
                "Expand over the transport.");
    }

    public static String roundPlanJson() {
        return Json.write(roundPlan());
    }

    public static Plan plan(SituationReport report, RoundPlan body) {
        return new Plan(report.seat(), report.seq(), report.callKind(), report.assumptions(), body,
                new Usage("test", 100, 0, 0, 50), "req-" + report.seq());
    }
}
