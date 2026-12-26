package ai.strategist.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Json;
import ai.api.Plan;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.brain.fixtures.Games;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatMemory;
import ai.strategist.client.StrategistClient;
import engine.catalog.UnitDefId;
import engine.command.Command;
import engine.state.BattleOutcome;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.UnitId;
import engine.view.RedactedEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.pcollections.TreePVector;

/** Where a round's plan comes from: the strategist when its plan works, a repaired one, or the best draft. */
class PlanSeatTest {

    private static final Games.Position OPENING =
            Games.playUntil(11, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
    private static final PlayerId ME = OPENING.whoMayAct();

    /** Answers each report with what the test says, or not at all. */
    private static final class Answers implements StrategistClient {
        final List<SituationReport> asked = new ArrayList<>();
        final Function<SituationReport, Optional<RoundPlan>> answer;

        Answers(Function<SituationReport, Optional<RoundPlan>> answer) {
            this.answer = answer;
        }

        @Override
        public boolean submit(SituationReport report) {
            asked.add(report);
            return true;
        }

        @Override
        public Optional<Plan> await(String seat, long seq, CallKind kind, Duration timeout) {
            SituationReport r = asked.get(asked.size() - 1);
            return answer.apply(r).map(p -> new Plan(seat, seq, kind, r.assumptions(), p, Usage.NONE, ""));
        }

        @Override
        public Optional<Plan> latest(String seat) {
            return Optional.empty();
        }
    }

    private static PlanSeat seat(StrategistClient client) {
        return new PlanSeat(ME, Games.CATALOG, 11, client, "g", Duration.ofSeconds(60));
    }

    private static Decision first(PlanSeat seat) {
        return seat.decide(OPENING.inputFor(ME), OPENING.memories().get(ME));
    }

    /** The second-best working draft: a plan that works and is not what the seat would play by itself. */
    private static RoundPlan other(SituationReport r) {
        RoundPlan p = Json.read(r.candidates().get(1).command(), RoundPlan.class);
        return new RoundPlan("the strategist's", p.orders(), p.notes());
    }

    private static RoundPlan impossible() {
        String home = OPENING.state().bases().values().stream().filter(b -> b.id().owner().equals(ME)).findFirst().orElseThrow()
                .planet().name();
        return new RoundPlan("impossible", List.of(new RoundPlan.Order(RoundPlan.OrderKind.BUILD, home, "", List.of(),
                List.of(new RoundPlan.Buy("base", 1, 0, "")))), "");
    }

    @Test
    void withoutAStrategistTheBestDraftIsPlayed() {
        PlanSeat seat = seat(StrategistClient.NONE);
        Decision d = first(seat);
        PlanSeat.Chosen chosen = seat.history().get(0);
        assertEquals("draft", chosen.source());
        assertEquals(List.of(), chosen.problems());
        assertEquals(chosen.drafts().get(0).plan(), chosen.plan());
        // PLAN-BG-080: the last token placed executes first, so the plan's last order goes down first.
        Command.PlaceOrder placed = (Command.PlaceOrder) d.command();
        RoundPlan.Order last = chosen.plan().orders().get(chosen.plan().orders().size() - 1);
        assertEquals(last.planet(), placed.planet().name());
        assertEquals(last.type().name(), placed.type().name());
    }

    @Test
    void aPlanThatWorksIsPlayedAsWritten() {
        Answers client = new Answers(r -> Optional.of(other(r)));
        PlanSeat seat = seat(client);
        first(seat);
        assertEquals("strategist", seat.history().get(0).source());
        assertEquals("the strategist's", seat.history().get(0).plan().goal());
        assertEquals(1, client.asked.size(), "one call for the round");
    }

    @Test
    void aPlanThatDoesNotWorkGoesBackOnceWithTheReason() {
        Answers client = new Answers(r -> Optional.of(r.callKind() == CallKind.REPAIR ? other(r) : impossible()));
        PlanSeat seat = seat(client);
        first(seat);
        assertEquals("strategist, repaired", seat.history().get(0).source());
        assertEquals(List.of(CallKind.DEEP, CallKind.REPAIR), client.asked.stream().map(SituationReport::callKind).toList());
        SituationReport repair = client.asked.get(1);
        assertTrue(repair.delta().contains("you already have a base there"), repair.delta());
        assertEquals("impossible", repair.lastPlan().orElseThrow().plan().goal());
    }

    @Test
    void aPlanThatStaysBrokenIsNotPlayed() {
        Answers client = new Answers(r -> Optional.of(impossible()));
        PlanSeat seat = seat(client);
        first(seat);
        assertEquals("draft, the strategist's plan does not work", seat.history().get(0).source());
        assertEquals(seat.history().get(0).drafts().get(0).plan(), seat.history().get(0).plan());
        assertEquals(2, client.asked.size());
    }

    @Test
    void noAnswerFallsBackToTheDraft() {
        PlanSeat seat = seat(new Answers(r -> Optional.empty()));
        first(seat);
        assertEquals("draft", seat.history().get(0).source());
    }

    @Test
    void theRoundIsPlannedWhileAnotherSeatPlacesFirst() {
        PlayerId other = OPENING.state().players().keySet().stream().filter(p -> !p.equals(ME)).findFirst().orElseThrow();
        Answers client = new Answers(r -> Optional.of(other(r)));
        PlanSeat seat = new PlanSeat(other, Games.CATALOG, 11, client, "g", Duration.ofSeconds(60));
        assertTrue(OPENING.inputFor(other).legal().isEmpty(), "it is not this seat's turn");
        seat.prepare(OPENING.inputFor(other), OPENING.memories().get(other));
        assertEquals("strategist", seat.history().get(0).source());
        assertEquals(List.of(), seat.history().get(0).problems());
        seat.prepare(OPENING.inputFor(other), OPENING.memories().get(other));
        assertEquals(1, client.asked.size(), "a round is planned once");
    }

    @Test
    void aRepairThatCouldNotComeInTimeIsNotAskedFor() {
        Answers client = new Answers(r -> Optional.of(impossible()));
        PlanSeat seat = new PlanSeat(ME, Games.CATALOG, 11, client, "g", Duration.ofSeconds(5));
        first(seat);
        assertTrue(client.asked.size() <= 1, "no repair with less than six seconds left");
        assertEquals(seat.history().get(0).drafts().get(0).plan(), seat.history().get(0).plan());
    }

    /** A failed attack leaves the board as it was; the next request said that every order had done its work, and the same attack was ordered again. */
    @Test
    void theNextRequestTellsHowTheBattlesWent() {
        PlayerId other = OPENING.state().players().keySet().stream().filter(p -> !p.equals(ME)).findFirst().orElseThrow();
        Answers client = new Answers(r -> Optional.of(other(r)));
        PlanSeat seat = seat(client);
        first(seat);
        PlanetId torus = new PlanetId("torus");
        SeatMemory next = OPENING.memories().get(ME)
                .afterEvent(new RedactedEvent.OrderTokenPlacedInBattle(torus, 3, ME, other))
                .afterEvent(new RedactedEvent.UnitDestroyed(ME, marine(ME, 0)))
                .afterEvent(new RedactedEvent.BattleOutcomeDetermined(BattleOutcome.BOTH_SURVIVE))
                .afterEvent(new RedactedEvent.UnitDestroyed(ME, marine(ME, 1)))
                .afterEvent(new RedactedEvent.BattleConcluded(torus, 3, ME, other))
                .afterEvent(new RedactedEvent.PlanningPhaseBegan(ME, TreePVector.empty(), TreePVector.empty()));
        seat.prepare(OPENING.inputFor(ME), next);
        String delta = client.asked.get(1).delta();
        assertTrue(delta.contains("- Your attack on torus/3 failed; you lost 2 terran_marine, " + other.leader() + " lost nothing."), delta);
    }

    private static UnitId marine(PlayerId owner, int index) {
        return new UnitId(owner, new UnitDefId("terran_marine"), index);
    }
}
