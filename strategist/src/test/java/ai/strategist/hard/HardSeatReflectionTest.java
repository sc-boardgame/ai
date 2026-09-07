package ai.strategist.hard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Strategist;
import ai.strategist.client.InProcessStrategistClient;
import ai.strategist.context.ContextBuilder;
import ai.strategist.plan.Scheduler;
import ai.strategist.plan.ThinkingClock;
import engine.ReduceResult;
import engine.command.Command;
import engine.event.Event;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * The reflection memo of docs/architecture.md §5.6.2 (slow tier) and §5.10: once a round with a
 * plan is over, the Hard seat posts one {@code reflection} report summarising what the round did
 * to the plan, and the answer's notes travel in every later report as {@code memo} — the next
 * round's draft and deep plans read the strategist's own hindsight. The memo is never a plan: it
 * does not enter the cache and cannot become the seat's current plan.
 */
class HardSeatReflectionTest {

    /** Answers every call at once: an empty plan for the round, a memo for a reflection. */
    static final class HindsightStrategist implements Strategist {
        final List<SituationReport> reports = new ArrayList<>();

        @Override
        public synchronized CompletableFuture<PlanResponse> plan(PlanRequest request) {
            SituationReport r = request.report();
            reports.add(r);
            RoundPlan e = RoundPlan.empty();
            String notes = r.callKind() == CallKind.REFLECTION
                    ? "Memo after round " + r.assumptions().round() + ": " + r.delta()
                    : "Round " + r.assumptions().round() + " plan.";
            RoundPlan body = new RoundPlan(e.plays(), e.orders(), e.buildPriorities(), e.researchPriorities(), e.aggression(),
                    e.holdAreas(), e.targetAreas(), e.postures(), e.retreatPolicy(), e.contingencies(), notes);
            Plan plan = new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), body, new Usage("scripted", 100, 0, 0, 20), "req");
            return CompletableFuture.completedFuture(new PlanResponse.Planned(plan));
        }

        synchronized List<SituationReport> of(CallKind kind) {
            return reports.stream().filter(r -> r.callKind() == kind).toList();
        }

        @Override
        public String name() {
            return "hindsight";
        }
    }

    @Test
    void theRoundIsReflectedOnceAndTheMemoReachesTheNextRoundsPlans() {
        long seed = 11;
        PlayerId us = Games.P1;
        PlayerId them = Games.P2;
        HindsightStrategist strategist = new HindsightStrategist();
        Scheduler scheduler = new Scheduler(strategist, PlanRequest::of);
        HardSeat seat = new HardSeat(us, Games.CATALOG, PolicyProfile.DEFAULT, new InProcessStrategistClient(scheduler), "memo",
                ThinkingClock.normal(), planner -> new ReflexBot(us, Games.CATALOG, PolicyProfile.DEFAULT, seed, planner));
        Map<PlayerId, Bot> bots = Map.of(us, seat, them, new ReflexBot(them, Games.CATALOG, PolicyProfile.DEFAULT, seed));
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        bots.keySet().forEach(p -> memories.put(p, SeatMemory.fresh(p)));

        GameState state = Games.newGame(seed, false);
        int commands = 0;
        // Play until our seat has placed its first order of round 3: two rounds with plans are over by then.
        while (commands < 4000 && !Games.isOver(state)
                && !(memories.get(us).round() == 3 && !memories.get(us).ownOrders().isEmpty())) {
            boolean acted = false;
            for (PlayerId p : List.of(us, them)) {
                List<Command> legal = Games.ENGINE.legalCommands(state, p);
                if (legal.isEmpty()) {
                    continue;
                }
                Decision d = bots.get(p).decide(new SeatInput(Games.ENGINE.viewFor(state, p), legal, commands), memories.get(p));
                ReduceResult r = Games.ENGINE.reduce(state, d.command());
                assertTrue(r instanceof ReduceResult.Reduced, () -> "refused " + d.command() + ": " + r);
                state = ((ReduceResult.Reduced) r).state();
                memories.put(p, memories.get(p).afterDecision(d));
                for (Event e : ((ReduceResult.Reduced) r).events()) {
                    for (PlayerId q : List.of(us, them)) {
                        memories.put(q, memories.get(q).afterEvent(EventRedactor.redact(e, q)));
                    }
                }
                commands++;
                acted = true;
                break;
            }
            assertTrue(acted, "stalled at " + state.flow().stack().get(0));
        }
        assertEquals(3, memories.get(us).round(), "the game reached round 3 (" + commands + " commands)");

        List<SituationReport> reflections = strategist.of(CallKind.REFLECTION);
        assertEquals(2, reflections.size(), "one reflection per completed round with a plan: " + reflections.stream().map(SituationReport::phase).toList());
        SituationReport first = reflections.get(0);
        assertEquals(Priority.BACKGROUND, first.priority());
        assertTrue(first.delta().startsWith("Round 1 is over."), first.delta());
        assertTrue(first.delta().contains("Our orders revealed:"), first.delta());
        assertTrue(first.lastPlan().isPresent(), "the reflection looks back at the round's plan");
        assertEquals(1, first.lastPlan().get().assumptions().round());
        assertTrue(reflections.get(1).delta().startsWith("Round 2 is over."), reflections.get(1).delta());

        // Round 2's plans read round 1's memo; round 3's read round 2's.
        for (CallKind kind : List.of(CallKind.DRAFT, CallKind.DEEP)) {
            List<SituationReport> plans = strategist.of(kind);
            assertTrue(plans.size() >= 3, kind + " asked for every round: " + plans.size());
            assertEquals("", plans.get(0).memo(), "nothing to reflect on before the first round");
            assertEquals("Memo after round 1: " + first.delta(), plans.get(1).memo());
            assertEquals("Memo after round 2: " + reflections.get(1).delta(), plans.get(2).memo());
        }
        assertEquals("Memo after round 2: " + reflections.get(1).delta(), seat.memo());
        assertEquals(2, seat.reflections());
        assertFalse(seat.cache().versions().stream().anyMatch(v -> v.plan().callKind() == CallKind.REFLECTION),
                "a memo is not a plan and never enters the cache");
        assertTrue(ContextBuilder.slowTier(strategist.of(CallKind.DEEP).get(1))
                .contains("## Your reflection on the round before\nMemo after round 1:"));
    }
}
