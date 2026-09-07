package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Json;
import ai.api.PlanValidator;
import ai.api.Priority;
import ai.api.SituationReport;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.strategist.Prompt;
import ai.strategist.TokenEstimate;
import ai.strategist.fixtures.Reports;
import engine.state.Frame;
import engine.state.PlayerId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** S3 done-when: a full prompt for a real mid-game view fits the token budget and validates. */
class ContextBuilderTest {

    private static Games.Position midGame() {
        // The second Planning phase of a real game: a round has been played, tokens are on the board.
        int[] planning = {0};
        return Games.playUntil(11, false, s -> {
            if (Games.topIs(s, Frame.PlanningFrame.class)) {
                Frame.PlanningFrame f = (Frame.PlanningFrame) s.flow().stack().get(0);
                if (f.pending().size() < 2) {
                    planning[0]++;
                }
                return planning[0] >= 1 && f.pending().size() == 1;
            }
            return false;
        });
    }

    @Test
    void aRealMidGameReportRendersEveryTierAndStaysUnderBudget() {
        Games.Position pos = midGame();
        PlayerId actor = pos.whoMayAct();
        SeatInput in = pos.inputFor(actor);
        SeatMemory memory = pos.memories().get(actor);
        ReportBuilder builder = new ReportBuilder(Games.CATALOG);
        SituationReport report = builder.build(in, memory, PolicyProfile.DEFAULT,
                new ReportBuilder.Extras("game-11", CallKind.DEEP, Priority.BACKGROUND, 45_000, Optional.empty(), "", List.of(),
                        new SituationReport.Budget(400_000, 1234), "",
                        List.of(new SituationReport.Candidate("BUILD on home", 12.0, "economy"))));

        assertEquals(actor.leader(), report.seat());
        assertEquals(pos.commands(), report.seq());
        assertTrue(report.phase().startsWith("Planning, round " + memory.round()), report.phase());
        assertTrue(report.board().contains("area 0 limit="), report.board());
        assertTrue(report.panels().contains("(you)"), report.panels());
        assertFalse(report.hand().isEmpty(), "the seat holds Combat cards");
        assertTrue(report.beliefs().contains("Event deck:"), report.beliefs());
        assertTrue(report.beliefs().contains("Conquest pace"), report.beliefs());
        assertTrue(report.universe().planets().stream().anyMatch(SituationReport.PlanetInfo::placeable));
        assertTrue(report.universe().plays().contains("EXPAND_FOUND_BASE"));
        assertEquals(memory.round(), report.assumptions().round());
        assertEquals("CP_RACE", report.assumptions().doctrine());
        assertEquals(16, report.assumptions().planetsHash().length());
        // The universe covers exactly the planets on the board text.
        for (SituationReport.PlanetInfo p : report.universe().planets()) {
            assertTrue(report.board().contains(p.id()), p.id());
        }
        // The report survives the wire.
        assertEquals(report, Json.read(Json.write(report), SituationReport.class));

        Prompt prompt = new ContextBuilder(Games.CATALOG).prompt(report);
        assertEquals(StaticPrefix.forFaction(Games.CATALOG, in.view().state().players().get(actor).faction(), false), prompt.staticPrefix());
        assertTrue(prompt.slowTier().contains("Doctrine: CP_RACE"));
        assertTrue(prompt.volatileTier().contains("## Board") && prompt.volatileTier().contains("## Pre-evaluated candidates"));
        int volatileTokens = TokenEstimate.of(prompt.volatileTier()) + TokenEstimate.of(prompt.slowTier());
        assertTrue(volatileTokens <= 6_000, "docs/architecture.md §5.6.2: the volatile tail is 3–6K tokens; got " + volatileTokens);
        assertTrue(prompt.estimatedTokens() <= 30_000, "whole prompt: " + prompt.estimatedTokens());
    }

    @Test
    void planetsHashTracksTheBoardNotTheHand() {
        Games.Position a = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        Games.Position placed = Games.playUntil(11, false, s -> false, a.commands() + 1);
        Games.Position regrouping = Games.playUntil(11, false, s -> Games.topIs(s, Frame.RegroupingFrame.class));
        PlayerId p1 = Games.P1;
        String ha = ReportBuilder.planetsHash(new ai.brain.board.Board(a.inputFor(p1).view(), Games.CATALOG));
        assertEquals(ha, ReportBuilder.planetsHash(new ai.brain.board.Board(a.inputFor(p1).view(), Games.CATALOG)));
        // A token placed does not move the hash (the surprise detectors watch the stacks); units moved and built do.
        assertEquals(ha, ReportBuilder.planetsHash(new ai.brain.board.Board(placed.inputFor(p1).view(), Games.CATALOG)));
        String hr = ReportBuilder.planetsHash(new ai.brain.board.Board(regrouping.inputFor(p1).view(), Games.CATALOG));
        assertTrue(!ha.equals(hr), "a round of execution changes the planets hash");
    }

    @Test
    void slowAndVolatileTiersRenderALastPlanAndDeviations() {
        SituationReport base = Reports.report();
        SituationReport report = new SituationReport(base.gameId(), base.seat(), base.seq(), CallKind.DRAFT, Priority.URGENT,
                8000, base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(),
                Optional.of(Reports.plan(base, Reports.roundPlan())), "",
                List.of(new SituationReport.Deviation(SituationReport.Deviation.Kind.ILLEGAL, "BUILD chau-sara", "no presence")),
                base.budget(), "player2 placed a token on tarsonis", base.universe(), base.assumptions());
        String slow = ContextBuilder.slowTier(report);
        assertTrue(slow.contains("## Your last plan (deep, round 2)"));
        assertTrue(slow.contains("Expand over the transport."));
        assertTrue(slow.contains("- illegal: BUILD chau-sara — no presence"));
        String vol = ContextBuilder.volatileTier(report);
        assertTrue(vol.contains("Call: draft (urgent)"));
        assertTrue(vol.endsWith("Answer with the plan JSON.\n"), vol);
        assertFalse(slow.contains("## Your reflection"), "no memo, no section");
        assertTrue(vol.contains("What changed since your plan: player2 placed a token on tarsonis"));
        assertTrue(vol.contains("Tarsonis [tarsonis], Chau Sara [chau-sara]"));
        assertTrue(PlanValidator.isValid(Reports.roundPlan(), report));
    }

    @Test
    void aReflectionCallAsksForAMemoAndTheMemoIsRenderedNextRound() {
        SituationReport base = Reports.report();
        SituationReport reflection = base.withCallKind(CallKind.REFLECTION);
        String vol = ContextBuilder.volatileTier(reflection);
        assertTrue(vol.contains("Call: reflection."), vol);
        assertTrue(vol.contains("This is a reflection call"), vol);
        assertTrue(vol.contains("Leave plays, orders and contingencies empty."), vol);
        assertFalse(vol.contains("Answer with the plan JSON."), vol);

        SituationReport next = new SituationReport(base.gameId(), base.seat(), base.seq(), CallKind.DEEP, base.priority(),
                base.deadlineMs(), base.faction(), base.broodWar(), base.phase(), base.board(), base.panels(), base.hand(),
                base.eventCardsHeld(), base.beliefs(), base.candidates(), base.profile(), base.lastPlan(),
                "The raid on Pridewater was a waste; keep the transport home.", base.deviations(), base.budget(), base.delta(),
                base.universe(), base.assumptions());
        String slow = ContextBuilder.slowTier(next);
        assertTrue(slow.contains("## Your reflection on the round before\nThe raid on Pridewater was a waste; keep the transport home.\n"), slow);
    }
}
