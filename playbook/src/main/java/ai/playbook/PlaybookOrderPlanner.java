package ai.playbook;

import ai.brain.board.Board;
import ai.brain.plan.HeuristicOrderPlanner;
import ai.brain.plan.OrderPlanner;
import ai.brain.plan.RankedPlacement;
import ai.brain.plan.SpecialOrderBudget;
import ai.brain.profile.Doctrine;
import ai.brain.reflex.Situation;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The play-driven order planner (docs/architecture.md §5.13 "Doctrine / reflex order planner"):
 * each placement, ground the playbook against the view, continue plays already in progress this
 * round (their remaining steps rank first), then take the highest-priority feasible plays under the
 * doctrine until four orders are placed. Timing is honoured by scaling a step's score with how well
 * the current cycle fits it (EARLY steps in cycles 1–2, LATE steps in cycles 3–4), so a
 * Build-below-Mobilize expansion comes out of the stack in the right order.
 */
public final class PlaybookOrderPlanner implements OrderPlanner {

    public static final String NAME = "playbook.orderPlanner";

    private final HeuristicOrderPlanner fallback = new HeuristicOrderPlanner();

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<RankedPlacement> rank(Situation s, List<Command.PlaceOrder> offered) {
        Board b = s.board();
        SeatMemory memory = s.memory();
        Doctrine doctrine = s.profile().doctrine();
        int cycle = memory.ownOrders().size() + 1;
        List<PlayInstance> feasible = PlayFinder.find(b, memory, s.profile().temperament());

        // Plays in progress this round, by instance id, with the steps already placed.
        Map<String, Integer> placedSteps = new HashMap<>();
        for (PlacedOrder o : memory.ownOrders()) {
            o.playInstance().ifPresent(id -> placedSteps.merge(id, 1, Integer::sum));
        }

        Map<Command.PlaceOrder, Double> best = new HashMap<>();
        Map<Command.PlaceOrder, String> bestInstance = new HashMap<>();
        for (PlayInstance instance : feasible) {
            int done = placedSteps.getOrDefault(instance.id(), 0);
            List<PlayInstance.Step> steps = instance.steps();
            if (done >= steps.size()) {
                continue;
            }
            PlayInstance.Step next = steps.get(done);
            if (PlayFinder.wouldCoverLaterStep(instance, next, memory)) {
                continue; // PLAN-BG-080: the step would land above the token it must stay below
            }
            double weight = doctrine.playWeight(instance.play().name()) * (1 + instance.worth() / 10.0);
            if (done > 0) {
                weight += 3; // finish what we started: the Build already sits below
            }
            weight *= timingFit(next.timing(), cycle);
            for (Command.PlaceOrder c : offered) {
                if (c.type() == next.type() && c.planet().equals(next.planet())) {
                    // A usable gold token is only a tiebreak between the two variants of the same
                    // step; one the Special Order Pool has no room for is a real cost (SPO-BW-035),
                    // because the play's step would be traded for an Event card instead of run.
                    double gold = SpecialOrderBudget.placementAdjustment(b, memory, c);
                    double score = weight * 10 + (gold > 0 ? 0.5 : gold);
                    if (score > best.getOrDefault(c, Double.NEGATIVE_INFINITY)) {
                        best.put(c, score);
                        bestInstance.put(c, instance.id());
                    }
                }
            }
        }
        // Everything else keeps the heuristic planner's opinion, scaled down so a play wins when one applies.
        List<RankedPlacement> out = new ArrayList<>();
        for (RankedPlacement h : fallback.rank(s, offered)) {
            Command.PlaceOrder c = h.command();
            if (best.containsKey(c)) {
                out.add(new RankedPlacement(c, best.get(c) + h.score() * 0.25, Optional.of(bestInstance.get(c))));
            } else {
                out.add(new RankedPlacement(c, h.score() * 0.5));
            }
        }
        return out;
    }

    /** How well a step's timing fits the current placement cycle (1–4). */
    static double timingFit(Play.Timing timing, int cycle) {
        return switch (timing) {
            case EARLY -> cycle <= 2 ? 1.0 : 0.6;
            case LATE -> cycle >= 3 ? 1.0 : 0.55;
            case ANY -> 1.0;
        };
    }

}
