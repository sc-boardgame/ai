package ai.brain.router;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.brain.seat.SeatInput;
import engine.state.Frame;
import engine.state.PlayerId;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** docs/architecture.md §5.3: the router reads the top frame plus offered kinds, never events. */
class DecisionRouterTest {

    @Test
    void planningPlacementIsRoutedFromThePlanningFrame() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        SeatInput in = pos.inputFor(actor);
        DecisionContext ctx = DecisionRouter.classify(in.view(), in.legal());
        assertEquals(Cluster.PLANNING_PLACE_ORDER, ctx.cluster());
        assertTrue(ctx.frame(Frame.PlanningFrame.class).isPresent());
    }

    @Test
    void setupClustersAreRecognised() {
        Games.Position pos = Games.playUntil(11, false, s -> {
            Frame top = s.flow().stack().get(0);
            return top instanceof Frame.SetupFrame f && f.step() == engine.state.SetupStep.PLACE_STARTING_FORCES;
        });
        PlayerId actor = pos.whoMayAct();
        SeatInput in = pos.inputFor(actor);
        Cluster c = DecisionRouter.classify(in.view(), in.legal()).cluster();
        assertTrue(Set.of(Cluster.SETUP_PLACE_STARTING_FORCES, Cluster.SINGLE_CANDIDATE).contains(c), c.name());
    }

    @Test
    void aWholeGameNeverRoutesToUnknown() {
        Set<Cluster> seen = EnumSet.noneOf(Cluster.class);
        // Sample the routing at every command of a game by stopping at increasing command counts.
        for (int n = 0; n < 160; n += 7) {
            final int stopAt = n;
            Games.Position pos;
            try {
                pos = Games.playUntil(11, false, s -> false, stopAt);
            } catch (IllegalStateException e) {
                break;
            }
            if (Games.isOver(pos.state())) {
                break;
            }
            PlayerId actor = pos.whoMayAct();
            SeatInput in = pos.inputFor(actor);
            Cluster c = DecisionRouter.classify(in.view(), in.legal()).cluster();
            assertTrue(c != Cluster.UNKNOWN, "unknown cluster at command " + n + " for kinds "
                    + DecisionRouter.classify(in.view(), in.legal()).kinds());
            seen.add(c);
        }
        assertTrue(seen.contains(Cluster.PLANNING_PLACE_ORDER));
        assertTrue(seen.contains(Cluster.EXECUTION_REVEAL) || seen.contains(Cluster.EXECUTION_EXECUTE_OR_EVENT));
    }
}
