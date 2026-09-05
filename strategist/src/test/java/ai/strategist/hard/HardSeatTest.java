package ai.strategist.hard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Strategist;
import ai.strategist.client.InProcessStrategistClient;
import ai.strategist.plan.Scheduler;
import ai.strategist.plan.ThinkingClock;
import engine.ReduceResult;
import engine.command.Command;
import engine.event.Event;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * The worked example of docs/architecture.md §5.11 as a position test: two players, Planning,
 * our plan places orders at home and on an expansion; the opponent drops a token on our home
 * planet right before our third placement. The surprise score rises into mode 2, the urgent draft
 * says "Build on home now", and the seat honours it.
 */
class HardSeatTest {

    /** Answers background calls with the round plan and the urgent draft with "Build on home now". */
    static final class WorkedExampleStrategist implements Strategist {
        final PlanetId home;
        final PlanetId expansion;
        int urgentCalls;

        WorkedExampleStrategist(PlanetId home, PlanetId expansion) {
            this.home = home;
            this.expansion = expansion;
        }

        @Override
        public CompletableFuture<PlanResponse> plan(PlanRequest request) {
            SituationReport r = request.report();
            RoundPlan e = RoundPlan.empty();
            RoundPlan body;
            if (r.priority() == Priority.URGENT) {
                urgentCalls++;
                assertTrue(r.delta().contains("enemy order on held planet on " + home.name()), r.delta());
                body = new RoundPlan(List.of(new RoundPlan.PlayChoice("ECONOMY_TURN", home.name(), "", 1)),
                        List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.BUILD, home.name(), "cover the token", RoundPlan.StackPreference.LATE)),
                        e.buildPriorities(), e.researchPriorities(), e.aggression(), e.holdAreas(), e.targetAreas(), e.postures(),
                        e.retreatPolicy(), e.contingencies(), "Build on home now, on top of the enemy token.");
            } else {
                body = new RoundPlan(List.of(),
                        List.of(new RoundPlan.OrderIntent(RoundPlan.OrderKind.RESEARCH, home.name(), "cards", RoundPlan.StackPreference.EARLY),
                                new RoundPlan.OrderIntent(RoundPlan.OrderKind.MOBILIZE, expansion.name(), "claim", RoundPlan.StackPreference.LATE)),
                        e.buildPriorities(), e.researchPriorities(), e.aggression(), e.holdAreas(), e.targetAreas(), e.postures(),
                        e.retreatPolicy(), e.contingencies(), "Research at home, expand.");
            }
            Plan plan = new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), body, new Usage("scripted", 100, 0, 0, 20), "req");
            return CompletableFuture.completedFuture(new PlanResponse.Planned(plan));
        }

        @Override
        public String name() {
            return "worked-example";
        }
    }

    @Test
    void anEnemyTokenOnOurHomeInCycleThreeRaisesModeTwoAndTheDraftIsHonoured() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId us = pos.whoMayAct();
        PlayerId them = us.equals(Games.P1) ? Games.P2 : Games.P1;
        GameState state = pos.state();
        Map<PlayerId, SeatMemory> memories = new HashMap<>(pos.memories());
        ai.brain.board.Board board = new ai.brain.board.Board(Games.ENGINE.viewFor(state, us), Games.CATALOG);
        PlanetId home = board.basesOf(us).get(0).planet();
        PlanetId expansion = board.placedPlanets().stream()
                .filter(p -> !p.equals(home) && board.mayPlaceOrder(us, p) && board.enemyUnitsOn(p).isEmpty() && !board.hasEnemyBaseOn(p))
                .findFirst().orElseThrow();

        WorkedExampleStrategist strategist = new WorkedExampleStrategist(home, expansion);
        Scheduler scheduler = new Scheduler(strategist, PlanRequest::of);
        HardSeat seat = new HardSeat(us, Games.CATALOG, PolicyProfile.DEFAULT, new InProcessStrategistClient(scheduler), "worked",
                ThinkingClock.normal(), planner -> new ReflexBot(us, Games.CATALOG, PolicyProfile.DEFAULT, 11, planner));

        int commands = pos.commands();
        int theirPlacements = 0;
        Decision last = null;
        while (memories.get(us).ownOrders().size() < 3) {
            PlayerId actor = null;
            for (PlayerId p : List.of(us, them)) {
                if (!Games.ENGINE.legalCommands(state, p).isEmpty()) {
                    actor = p;
                    break;
                }
            }
            List<Command> legal = Games.ENGINE.legalCommands(state, actor);
            Command command;
            if (actor.equals(us)) {
                last = seat.decide(new SeatInput(Games.ENGINE.viewFor(state, us), legal, commands), memories.get(us));
                command = last.command();
            } else {
                // The opponent's script: elsewhere first, then a token on our home planet.
                theirPlacements++;
                boolean onHome = theirPlacements == 2;
                command = legal.stream().filter(c -> c instanceof Command.PlaceOrder o && o.planet().equals(home) == onHome
                        && !o.planet().equals(expansion)).findFirst().orElseThrow();
            }
            ReduceResult r = Games.ENGINE.reduce(state, command);
            assertTrue(r instanceof ReduceResult.Reduced, "refused " + command + ": " + r);
            state = ((ReduceResult.Reduced) r).state();
            final PlayerId acted = actor;
            memories.put(acted, actor.equals(us) ? memories.get(us).afterDecision(last) : memories.get(them).afterCommand(command));
            for (Event e : ((ReduceResult.Reduced) r).events()) {
                for (PlayerId q : List.of(us, them)) {
                    memories.put(q, memories.get(q).afterEvent(EventRedactor.redact(e, q)));
                }
            }
            commands++;
        }

        List<HardSeat.Wait> waits = seat.waits();
        assertEquals(3, waits.size(), "one strategic decision per placement");
        assertEquals(WaitMode.ACT, waits.get(0).mode(), waits.get(0).toString());
        assertEquals(WaitMode.ACT, waits.get(1).mode(), waits.get(1).toString());
        HardSeat.Wait third = waits.get(2);
        assertEquals(WaitMode.DRAFT, third.mode(), "mode 2: " + third);
        assertTrue(third.score() >= 3.0 && third.score() < 6.0, third.toString());
        assertTrue(third.contributions().stream().anyMatch(c -> c.detector() == SurpriseScore.Detector.ENEMY_ORDER_ON_HELD_PLANET
                && c.planet().equals(home.name())), third.toString());
        assertEquals("plan arrived", third.outcome());
        assertEquals(1, strategist.urgentCalls);
        assertEquals(new Command.PlaceOrder(us, OrderType.BUILD, home, false), last.command(), last.toString());
        assertTrue(last.provider().endsWith("+plan.v3"), last.provider());
        assertEquals(3, seat.cache().size(), "draft, deep, urgent draft");
        assertEquals(List.of((long) commands - 1), seat.cache().versions().get(2).usedBy());
        // The background plan was honoured in cycles 1 and 2: Research at home, Mobilize on the expansion.
        List<engine.state.OrderType> placed = memories.get(us).ownOrders().stream().map(o -> o.type()).toList();
        assertEquals(List.of(OrderType.RESEARCH, OrderType.MOBILIZE, OrderType.BUILD), placed);
        assertEquals(home, memories.get(us).ownOrders().get(0).planet());
        assertEquals(expansion, memories.get(us).ownOrders().get(1).planet());
        assertTrue(ThinkingClock.normal().remaining(1).compareTo(java.time.Duration.ZERO) > 0);
    }

    @Test
    void withoutAStrategistTheHardSeatIsItsInnerBot() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId us = pos.whoMayAct();
        Scheduler scheduler = new Scheduler(ai.strategist.NullStrategist.INSTANCE, PlanRequest::of);
        HardSeat seat = new HardSeat(us, Games.CATALOG, PolicyProfile.DEFAULT, new InProcessStrategistClient(scheduler), "none",
                ThinkingClock.normal(), planner -> new ReflexBot(us, Games.CATALOG, PolicyProfile.DEFAULT, 11, planner));
        SeatInput in = pos.inputFor(us);
        Decision d = seat.decide(in, pos.memories().get(us));
        Decision reflex = new ReflexBot(us, Games.CATALOG, PolicyProfile.DEFAULT, 11, new ai.playbook.PlaybookOrderPlanner())
                .decide(in, pos.memories().get(us));
        assertEquals(reflex.command(), d.command());
        assertEquals(Optional.of(WaitMode.ACT), seat.lastWait().map(HardSeat.Wait::mode));
        assertEquals(0, seat.cache().size());
        assertEquals(2, scheduler.stats().noPlan(), "draft and deep were asked for and declined");
    }
}
