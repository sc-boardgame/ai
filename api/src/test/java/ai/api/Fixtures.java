package ai.api;

import java.util.List;
import java.util.Optional;

/** Hand-built reports and plans for the api tests. */
final class Fixtures {

    private Fixtures() {
    }

    static SituationReport report() {
        return new SituationReport(
                "g1", "player1", 42, CallKind.DEEP, Priority.BACKGROUND, 30_000, "KERRIGAN", false,
                "Planning, cycle 1 of 4, you place next",
                "Tarsonis [tarsonis]\n  area 0 limit=3 cp=1 player1:zergling x2 base(player1)\n",
                "player1 KERRIGAN cp=2 workers=6/6 hand=4 bases=1\nplayer2 RAYNOR cp=1 workers=5/5 hand=6 bases=1\n",
                List.of(new SituationReport.CardText("c12", "Frenzy", "+2 attack for Zerglings")),
                List.of(),
                "threats: tarsonis 0; chau-sara 3 (player2 transport on the route)",
                List.of(new SituationReport.Candidate("BUILD tarsonis", 12.5, "economy"),
                        new SituationReport.Candidate("MOBILIZE chau-sara", 9.0, "claims 2 cp")),
                new SituationReport.ProfileSummary("CP_RACE", "BALANCED", "Kerrigan: ruthless"),
                Optional.empty(),
                new SituationReport.Budget(400_000, 12_000),
                "",
                SituationReport.Question.NONE,
                new SituationReport.Universe(
                        List.of(new SituationReport.PlanetInfo("tarsonis", "Tarsonis", 3, true),
                                new SituationReport.PlanetInfo("chau-sara", "Chau Sara", 2, true),
                                new SituationReport.PlanetInfo("pridewater", "Pridewater", 4, false)),
                        List.of("player1", "player2"), List.of("RAYNOR"), 2, 1),
                new Assumptions(42, 2, "CP_RACE", "h1", List.of()));
    }

    static RoundPlan plan() {
        return new RoundPlan("Found a base on Chau Sara and keep the home base garrisoned.",
                List.of(new RoundPlan.Order(RoundPlan.OrderKind.BUILD, "tarsonis", "a transport and workers", List.of(),
                                List.of(new RoundPlan.Buy("transport", 1, RoundPlan.ANY_AREA, "chau-sara"),
                                        new RoundPlan.Buy("worker", 2, RoundPlan.ANY_AREA, ""))),
                        new RoundPlan.Order(RoundPlan.OrderKind.MOBILIZE, "chau-sara", "land first",
                                List.of(new RoundPlan.Move("zerg_zergling", 2, "tarsonis", RoundPlan.ANY_AREA, 1)), List.of()),
                        new RoundPlan.Order(RoundPlan.OrderKind.BUILD, "chau-sara", "found a base", List.of(),
                                List.of(new RoundPlan.Buy("base", 1, 1, "")))),
                "Expand over the transport, keep the home base garrisoned.");
    }

    static Plan wirePlan() {
        return new Plan("player1", 42, CallKind.DEEP, new Assumptions(42, 2, "CP_RACE", "h1", List.of()), plan(),
                new Usage("claude-opus-5", 9000, 12000, 0, 800), "req_1");
    }
}
