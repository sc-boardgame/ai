package ai.brain.reflex.policies;

import ai.brain.plan.OrderPlanner;
import ai.brain.plan.RankedPlacement;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.command.Command;
import engine.state.PlayerId;
import engine.view.RedactedOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.pcollections.PVector;

/**
 * The Planning phase: hands {@code PlaceOrder} choices to the {@link OrderPlanner}; Defend orders
 * ({@code DEF-BW-*}) go where an enemy can reach our base; the end-of-phase bonus-order choices are
 * declined by the reflex layer. Khala Devotee's end-of-phase rotation ({@code PLAN-BG-080}, BW10.13)
 * lifts our own buried token above an opponent's, and is declined everywhere it would do the reverse.
 */
public final class PlanningPolicy implements Policy {

    private final OrderPlanner planner;

    public PlanningPolicy(OrderPlanner planner) {
        this.planner = planner;
    }

    public static final String ROTATION = "reflex.planning.rotation";

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case PLANNING_PLACE_ORDER -> {
                List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
                List<RankedPlacement> ranked = planner.rank(s, offered);
                List<Candidate> candidates = ranked.stream().map(r -> new Candidate(r.command(), r.score())).toList();
                Decision chosen = s.choose(candidates, s.profile().temperature().strategic(), planner.name());
                Optional<String> instance = ranked.stream()
                        .filter(r -> r.command().equals(chosen.command()))
                        .findFirst().flatMap(RankedPlacement::playInstance);
                yield Optional.of(instance.map(chosen::withPlayInstance).orElse(chosen));
            }
            case PLANNING_DEFEND_ORDER -> Optional.empty();
            case PLANNING_CLOSE_CHOICE -> rotation(s);
            default -> Optional.empty();
        };
    }

    /**
     * {@code PLAN-BG-080} via Khala Devotee: a stack's first entry is its bottom token, executed
     * last; rotating moves it to the top, executed first. Worth it where that bottom token is ours
     * and the top one an opponent's — our order then resolves before theirs. Otherwise decline.
     */
    private static Optional<Decision> rotation(Situation s) {
        List<Command.RotateOrderStack> rotations = s.offered(Command.RotateOrderStack.class);
        Optional<Command.DeclineOrderStackRotation> decline =
                s.offered(Command.DeclineOrderStackRotation.class).stream().findFirst();
        if (rotations.isEmpty() || decline.isEmpty()) {
            return Optional.empty();
        }
        PlayerId me = s.board().me();
        List<Candidate> candidates = new ArrayList<>();
        candidates.add(new Candidate(decline.get(), 0.0));
        for (Command.RotateOrderStack c : rotations) {
            PVector<RedactedOrder> stack = s.board().view().orderStacks().get(c.planet());
            double score = -1;
            if (stack != null && stack.size() >= 2) {
                boolean bottomOurs = stack.get(0).owner().equals(me);
                boolean topOurs = stack.get(stack.size() - 1).owner().equals(me);
                score = bottomOurs && !topOurs ? 1 + s.board().planetValue(c.planet()) * 0.01
                        : !bottomOurs && topOurs ? -2 : -1;
            }
            candidates.add(new Candidate(c, score));
        }
        Candidate best = candidates.stream().max(Comparator.comparingDouble(Candidate::score)).orElseThrow();
        return Optional.of(s.decide(best.command(), ROTATION, candidates));
    }
}
