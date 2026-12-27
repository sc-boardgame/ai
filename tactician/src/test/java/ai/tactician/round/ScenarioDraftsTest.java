package ai.tactician.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.RoundPlan.OrderKind;
import ai.api.RoundPlan;
import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.catalog.Faction;
import engine.query.ScenarioQuery;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.UnitLocation;
import engine.state.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the seat thinks of by itself in Eye of the Storm: one side guards the Overmind, the other goes there. */
class ScenarioDraftsTest {

    private static final GameState START = Games.playUntil(Games.newGame(3, true, 3, Variant.EYE_OF_THE_STORM), 3,
            s -> Games.topIs(s, Frame.PlanningFrame.class), Integer.MAX_VALUE, (state, seat, input, memory, decision) -> {
            }).state();

    private static Board as(Faction faction) {
        return new Board(Games.ENGINE.viewFor(START, ScenarioQuery.playerOf(START, faction).orElseThrow()), Games.CATALOG);
    }

    @Test
    void nobodyLeavesTheOvermindsArea() {
        UnitLocation.InArea overmind = ScenarioQuery.overmindArea(START).orElseThrow();
        List<RoundPlan> drafts = PlanDrafts.drafts(as(Faction.OVERMIND));
        assertTrue(drafts.stream().anyMatch(p -> p.goal().startsWith("Guard area " + overmind.areaIndex())));
        assertFalse(drafts.stream().flatMap(p -> p.orders().stream()).filter(o -> o.type() == OrderKind.MOBILIZE)
                .flatMap(o -> o.moves().stream())
                .anyMatch(m -> m.from().equals(overmind.planet().name()) && m.fromArea() == overmind.areaIndex()));
    }

    @Test
    void theOthersMoveTowardsIt() {
        String target = ScenarioQuery.overmindArea(START).orElseThrow().planet().name();
        assertTrue(PlanDrafts.drafts(as(Faction.RAYNOR)).stream().anyMatch(p -> p.goal().endsWith("towards " + target)));
    }

    @Test
    void whoeverPlaysTwoFactionsPlansEightOrders() {
        Board b = as(Faction.RAYNOR);
        assertEquals(8, b.ordersPerRound());
        assertTrue(PlanDrafts.drafts(b).stream().allMatch(p -> p.orders().size() == 8));
    }
}
