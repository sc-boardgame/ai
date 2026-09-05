package ai.brain.reflex;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.catalog.ResourceType;
import engine.command.Command;
import engine.command.Payment;
import engine.query.ResourcePaymentQuery;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.ResourceCardId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PaymentPlannerTest {

    private static final PlayerId ME = new PlayerId("player1");
    private static final ResourceCardId PERM = new ResourceCardId.PermanentResourceId(ME, 0);
    private static final ResourceCardId SAFE = new ResourceCardId.AreaResourceCardId(new PlanetId("a"), 0);
    private static final ResourceCardId RISK = new ResourceCardId.AreaResourceCardId(new PlanetId("b"), 1);

    @Test
    void permanentFirstThenAtRiskWithADenyingForceMine() {
        List<PaymentPlanner.Source> sources = List.of(
                new PaymentPlanner.Source(SAFE, ResourceType.MINERAL, 3, 0, false, false, false),
                new PaymentPlanner.Source(RISK, ResourceType.MINERAL, 1, 0, false, true, true),
                new PaymentPlanner.Source(PERM, ResourceType.MINERAL, 1, 0, true, false, false));
        Map<ResourceCardId, Integer> workers = PaymentPlanner.allocate(Map.of(ResourceType.MINERAL, 4), sources).orElseThrow();
        assertEquals(1, workers.get(PERM));
        assertEquals(2, workers.get(RISK), "the at-risk card is force-mined once to deny it");
        assertEquals(1, workers.get(SAFE));
    }

    @Test
    void unaffordablePriceLeavesTheCanonicalPayment() {
        List<PaymentPlanner.Source> sources = List.of(new PaymentPlanner.Source(SAFE, ResourceType.GAS, 1, 0, false, false, false));
        assertEquals(Optional.empty(), PaymentPlanner.allocate(Map.of(ResourceType.GAS, 3), sources));
    }

    @Test
    void composedPaymentsAreLegalOnRealBuildPositions() {
        int checked = 0;
        for (long seed : new long[] {5, 6}) {
            Games.Position pos = Games.playUntil(seed, false, s -> Games.topIs(s, Frame.BuildFrame.class));
            PlayerId actor = pos.whoMayAct();
            Board b = new Board(Games.ENGINE.viewFor(pos.state(), actor), Games.CATALOG);
            for (Command c : Games.ENGINE.legalCommands(pos.state(), actor)) {
                Optional<Payment> canonical = PaymentPlanner.paymentOf(c);
                if (canonical.isEmpty() || canonical.get().workers().isEmpty()) {
                    continue;
                }
                Payment composed = PaymentPlanner.compose(b, canonical.get());
                assertTrue(ResourcePaymentQuery.isLegalAssignment(pos.state(), Games.CATALOG, actor, composed.workers()), c.toString());
                assertEquals(PaymentPlanner.priceOf(b, canonical.get()), PaymentPlanner.priceOf(b, composed));
                assertTrue(Games.ENGINE.reduce(pos.state(), PaymentPlanner.withPayment(c, composed)) instanceof engine.ReduceResult.Reduced,
                        () -> "refused " + PaymentPlanner.withPayment(c, composed));
                checked++;
            }
        }
        assertTrue(checked > 0);
    }
}
