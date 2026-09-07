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
                "Last round: the expansion held, the raid on Pridewater was a waste; keep the transport home.",
                List.of(),
                new SituationReport.Budget(400_000, 12_000),
                "",
                new SituationReport.Universe(
                        List.of(new SituationReport.PlanetInfo("tarsonis", "Tarsonis", 3, true),
                                new SituationReport.PlanetInfo("chau-sara", "Chau Sara", 2, true),
                                new SituationReport.PlanetInfo("pridewater", "Pridewater", 4, false)),
                        List.of("EXPAND_FOUND_BASE", "CLAIM_AREAS", "ECONOMY_TURN", "ASSAULT"),
                        List.of("player1", "player2"), 2, 1),
                new Assumptions(42, 2, "CP_RACE", "h1", List.of()));
    }

    static RoundPlan plan() {
        return new RoundPlan(
                List.of(new RoundPlan.PlayChoice("EXPAND_FOUND_BASE", "chau-sara", "tarsonis", 1),
                        new RoundPlan.PlayChoice("ECONOMY_TURN", "tarsonis", "", 2)),
                List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, "chau-sara", "found a base", RoundPlan.StackPreference.EARLY),
                        new RoundPlan.OrderIntent(RoundPlan.OrderKind.MOBILIZE, "chau-sara", "land first", RoundPlan.StackPreference.LATE),
                        new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, "tarsonis", "workers", RoundPlan.StackPreference.ANY)),
                List.of("worker", "zergling"), List.of("Frenzy"), RoundPlan.Aggression.MEDIUM,
                List.of(new RoundPlan.AreaRef("tarsonis", 0)), List.of(new RoundPlan.AreaRef("chau-sara", 1)),
                List.of(new RoundPlan.Posture("tarsonis", RoundPlan.PostureKind.FORTRESS, List.of(0))),
                RoundPlan.RetreatPolicy.WHEN_OUTNUMBERED,
                List.of(new Contingency(Trigger.onPlanet(TriggerKind.ENEMY_ORDER_PLACED_ON_PLANET, "tarsonis"),
                                Directive.order("BUILD", "tarsonis", "cover the token with our Build")),
                        new Contingency(Trigger.atLeast(TriggerKind.END_DRAWS_NEAR_COUNT, 1),
                                Directive.play("CLAIM_AREAS", "tarsonis", "race for points"))),
                "Expand over the transport, keep the home base garrisoned.");
    }

    static Plan wirePlan() {
        return new Plan("player1", 42, CallKind.DEEP, new Assumptions(42, 2, "CP_RACE", "h1", List.of()), plan(),
                new Usage("claude-opus-5", 9000, 12000, 0, 800), "req_1");
    }
}
