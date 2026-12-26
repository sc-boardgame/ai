package ai.tactician.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.RoundPlan;
import ai.api.RoundPlan.Order;
import ai.api.RoundPlan.OrderKind;
import ai.brain.board.Board;
import ai.brain.eval.Evaluator;
import ai.brain.fixtures.Games;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Plans written by rule work when played out in the engine, and a plan that cannot work is told why. */
class PlanTrialTest {

    private static final Games.Position OPENING =
            Games.playUntil(11, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
    private static final PlayerId ME = OPENING.whoMayAct();
    private static final SeatInput INPUT = OPENING.inputFor(ME);
    private static final SeatMemory MEMORY = OPENING.memories().get(ME);
    private static final Board BOARD = new Board(INPUT.view(), Games.CATALOG);
    private static final PlanTrial TRIAL = new PlanTrial(ME, Games.CATALOG, 11, new Evaluator());

    private static RoundPlan expansion() {
        return PlanDrafts.drafts(BOARD).stream().filter(p -> p.goal().startsWith("Found a base on")).findFirst().orElseThrow();
    }

    private static Board after(RoundPlan plan) {
        PlanTrial.Rehearsal r = TRIAL.rehearse(plan, INPUT, MEMORY);
        assertTrue(r.completed(), "the round was played to its end");
        return new Board(Games.ENGINE.viewFor(r.end(), ME), Games.CATALOG);
    }

    @Test
    void theOpeningExpansionFoundsItsBase() {
        RoundPlan plan = expansion();
        assertEquals(List.of(), TRIAL.rehearse(plan, INPUT, MEMORY).problems());
        PlanetId target = new PlanetId(plan.goal().substring("Found a base on ".length()));
        Board end = after(plan);
        assertTrue(end.baseOf(ME, target).isPresent(), "a base stands on " + target);
        assertFalse(end.unitsOf(ME, target).isEmpty(), "and units guard it");
    }

    /** ui-browser#88: the Build ran before anyone had landed. */
    @Test
    void aBuildBeforeTheLandingIsReported() {
        RoundPlan good = expansion();
        List<Order> orders = new ArrayList<>(good.orders());
        int land = -1;
        for (int i = 0; i < orders.size(); i++) {
            land = orders.get(i).type() == OrderKind.MOBILIZE ? i : land;
        }
        Order mobilize = orders.remove(land);
        orders.add(mobilize);
        List<String> problems = TRIAL.rehearse(new RoundPlan(good.goal(), orders, ""), INPUT, MEMORY).problems();
        assertTrue(problems.stream().anyMatch(p -> p.contains("you have neither a base nor a unit there")), problems.toString());
    }

    @Test
    void aMoveWithoutATransportIsReported() {
        PlanetId home = BOARD.basesOf(ME).get(0).planet();
        PlanetId far = BOARD.placedPlanets().stream().filter(p -> !p.equals(home) && BOARD.unitsOf(ME, p).isEmpty()
                && BOARD.transportRoutesOf(ME, p).isEmpty()
                && INPUT.legal().stream().anyMatch(c -> c instanceof engine.command.Command.PlaceOrder o && o.planet().equals(p)))
                .findFirst().orElseThrow();
        String unit = BOARD.unitsOf(ME, home).get(0).id().type().key();
        RoundPlan plan = new RoundPlan("", List.of(new Order(OrderKind.MOBILIZE, far.name(), "",
                List.of(new RoundPlan.Move(unit, 1, home.name(), RoundPlan.ANY_AREA, 0)), List.of())), "");
        List<String> problems = TRIAL.rehearse(plan, INPUT, MEMORY).problems();
        assertTrue(problems.stream().anyMatch(p -> p.contains("one transport away")), problems.toString());
    }

    @Test
    void theBestDraftHasNoFaultAndUsesFourOrders() {
        List<PlanDrafts.Tried> ranked = PlanDrafts.ranked(TRIAL, BOARD, INPUT, MEMORY);
        assertEquals(List.of(), ranked.get(0).problems());
        assertEquals(4, ranked.get(0).plan().orders().size());
    }
}
