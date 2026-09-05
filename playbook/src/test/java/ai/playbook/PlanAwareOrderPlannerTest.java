package ai.playbook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Directive;
import ai.api.RoundPlan;
import ai.api.SituationReport.Deviation;
import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.plan.RankedPlacement;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * S6: the plan-aware planner ranks the plan's plays and orders first and reports every deviation
 * as data (docs/architecture.md §5.6 "Contract with the lower layers").
 */
class PlanAwareOrderPlannerTest {

    private static final Games.Position POS = Games.playUntil(11, false, s -> Games.topIs(s, engine.state.Frame.PlanningFrame.class));
    private static final PlayerId ACTOR = POS.whoMayAct();

    private static Situation situation(SeatMemory memory) {
        SeatInput in = POS.inputFor(ACTOR);
        return new Situation(DecisionRouter.classify(in.view(), in.legal()), in, memory,
                new Board(in.view(), Games.CATALOG), PolicyProfile.DEFAULT, DecisionRng.of(1, ACTOR, in.seq()));
    }

    private static RoundPlan plan(List<RoundPlan.PlayChoice> plays, List<RoundPlan.OrderIntent> orders) {
        RoundPlan e = RoundPlan.empty();
        return new RoundPlan(plays, orders, e.buildPriorities(), e.researchPriorities(), e.aggression(), e.holdAreas(),
                e.targetAreas(), e.postures(), e.retreatPolicy(), e.contingencies(), "test");
    }

    private static RankedPlacement top(List<RankedPlacement> ranked) {
        return ranked.stream().max(Comparator.comparingDouble(RankedPlacement::score)).orElseThrow();
    }

    @Test
    void withoutAdviceItIsThePlaybookPlanner() {
        Situation s = situation(POS.memories().get(ACTOR));
        List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
        PlanAwareOrderPlanner planner = new PlanAwareOrderPlanner(sit -> Optional.empty(), d -> { });
        assertEquals(new PlaybookOrderPlanner().rank(s, offered), planner.rank(s, offered));
        assertEquals("playbook.planAware", planner.name());
    }

    @Test
    void plannedPlayAndOrdersRankFirstAndInfeasibleOnesAreReportedIllegal() {
        Situation s = situation(POS.memories().get(ACTOR));
        List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
        PlanetId home = s.board().basesOf(ACTOR).get(0).planet();
        PlanetId unreachable = s.board().placedPlanets().stream().filter(p -> !s.board().mayPlaceOrder(ACTOR, p)).findFirst().orElseThrow();
        PlanetId enemyFree = s.board().placedPlanets().stream()
                .filter(p -> s.board().enemyUnitsOn(p).isEmpty() && !p.equals(home)).findFirst().orElseThrow();
        RoundPlan plan = plan(
                List.of(new RoundPlan.PlayChoice("ECONOMY_TURN", home.name(), "", 1),
                        new RoundPlan.PlayChoice("ASSAULT", enemyFree.name(), "", 2),
                        new RoundPlan.PlayChoice("NUKE", home.name(), "", 3)),
                List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.RESEARCH, home.name(), "cards", RoundPlan.StackPreference.ANY),
                        new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, unreachable.name(), "", RoundPlan.StackPreference.ANY)));
        PlanAwareOrderPlanner.Ranking r = new PlanAwareOrderPlanner(sit -> Optional.empty(), d -> { })
                .rankWithPlan(s, offered, new PlanAwareOrderPlanner.Advice(plan, List.of(), 1));

        RankedPlacement first = top(r.placements());
        assertEquals(OrderType.BUILD, first.command().type());
        assertEquals(home, first.command().planet());
        assertEquals(Optional.of("ECONOMY_TURN(" + home.name() + ")"), first.playInstance());
        RankedPlacement research = r.placements().stream()
                .filter(p -> p.command().type() == OrderType.RESEARCH && p.command().planet().equals(home)).findFirst().orElseThrow();
        assertTrue(research.score() > 150, "the plan's order is boosted: " + research);
        List<String> intents = r.deviations().stream().map(Deviation::intent).toList();
        assertEquals(List.of("ASSAULT(" + enemyFree.name() + ")", "NUKE(" + home.name() + ")", "BUILD on " + unreachable.name()), intents);
        assertTrue(r.deviations().stream().allMatch(d -> d.kind() == Deviation.Kind.ILLEGAL));
        assertTrue(r.deviations().get(0).reason().contains("preconditions"));
        assertTrue(r.deviations().get(1).reason().contains("no such play"));
        assertTrue(r.deviations().get(2).reason().contains("PLAN-BG-040"));
    }

    @Test
    void aContingencyDirectiveOutranksThePlanAndAHarmfulOrderIsDominated() {
        Situation base = situation(POS.memories().get(ACTOR));
        PlanetId home = base.board().basesOf(ACTOR).get(0).planet();
        PlanetId enemyHome = base.board().placedPlanets().stream().filter(p -> base.board().hasEnemyBaseOn(p)).findFirst().orElseThrow();
        assertTrue(base.board().mayPlaceOrder(ACTOR, enemyHome), "the enemy home is adjacent in this position");
        // Our own Mobilize already sits on the enemy planet; a Build placed above it would execute first (PLAN-BG-080).
        SeatMemory memory = POS.memories().get(ACTOR).afterCommand(new Command.PlaceOrder(ACTOR, OrderType.MOBILIZE, enemyHome, false));
        Situation s = situation(memory);
        List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
        RoundPlan plan = plan(List.of(new RoundPlan.PlayChoice("TECH_UP", home.name(), "", 1)),
                List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, enemyHome.name(), "", RoundPlan.StackPreference.LATE)));
        PlanAwareOrderPlanner.Ranking r = new PlanAwareOrderPlanner(sit -> Optional.empty(), d -> { }).rankWithPlan(s, offered,
                new PlanAwareOrderPlanner.Advice(plan, List.of(Directive.order("BUILD", home.name(), "cover the token")), 2));
        RankedPlacement first = top(r.placements());
        assertEquals(OrderType.BUILD, first.command().type());
        assertEquals(home, first.command().planet());
        assertTrue(first.score() > 900, "directive bonus: " + first);
        Deviation dominated = r.deviations().stream().filter(d -> d.kind() == Deviation.Kind.DOMINATED).findFirst().orElseThrow();
        assertEquals("BUILD on " + enemyHome.name(), dominated.intent());
        RankedPlacement harmful = r.placements().stream()
                .filter(p -> p.command().type() == OrderType.BUILD && p.command().planet().equals(enemyHome)).findFirst().orElseThrow();
        assertTrue(harmful.score() < 0, "not boosted: " + harmful);
    }

    @Test
    void ordersAlreadyPlacedThisRoundAreNotAskedForAgain() {
        Situation base = situation(POS.memories().get(ACTOR));
        PlanetId home = base.board().basesOf(ACTOR).get(0).planet();
        SeatMemory memory = POS.memories().get(ACTOR).afterCommand(new Command.PlaceOrder(ACTOR, OrderType.RESEARCH, home, false));
        Situation s = situation(memory);
        RoundPlan plan = plan(List.of(), List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.RESEARCH, home.name(), "", RoundPlan.StackPreference.ANY)));
        List<Deviation> sink = new java.util.ArrayList<>();
        PlanAwareOrderPlanner planner = new PlanAwareOrderPlanner(sit -> Optional.of(new PlanAwareOrderPlanner.Advice(plan, List.of(), 1)), sink::addAll);
        List<RankedPlacement> ranked = planner.rank(s, s.offered(Command.PlaceOrder.class));
        assertEquals(new PlaybookOrderPlanner().rank(s, s.offered(Command.PlaceOrder.class)), ranked, "nothing left to boost");
        assertEquals(List.of(), sink);
    }
}
