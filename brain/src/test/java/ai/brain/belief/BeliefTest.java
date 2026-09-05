package ai.brain.belief;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.Frame;
import engine.state.OrderType;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePSet;

class BeliefTest {

    private static final PlayerId OTHER = new PlayerId("player2");

    @Test
    void cardKnowledgeAccumulatesPublicHandFactsAndForgetsDiscards() {
        CardKnowledge k = CardKnowledge.NONE
                .afterEvent(new RedactedEvent.CombatCardsRecoveredByStrategy(OTHER, new EventCardId(3),
                        HashTreePSet.from(java.util.List.of(new CardId(5), new CardId(6)))));
        assertEquals(2, k.knownInHandOf(OTHER).size());
        k = k.afterEvent(new RedactedEvent.CombatCardsDiscarded(OTHER, HashTreePSet.singleton(new CardId(5))));
        assertEquals(HashTreePSet.singleton(new CardId(6)), k.knownInHandOf(OTHER));
        assertTrue(k.knownInHandOf(new PlayerId("player3")).isEmpty());
    }

    @Test
    void bundledPriorsSumToOnePerContext() {
        OrderPriors priors = OrderPriors.bundled();
        for (OrderPriors.Context c : OrderPriors.Context.values()) {
            double sum = 0;
            for (OrderType t : OrderType.values()) {
                sum += priors.weight(c, t);
            }
            assertEquals(1.0, sum, 1e-6, c.name());
        }
        assertTrue(priors.weight(OrderPriors.Context.ADJACENT, OrderType.MOBILIZE) > priors.weight(OrderPriors.Context.ADJACENT, OrderType.RESEARCH));
    }

    @Test
    void tempoReadsTheBoard() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        Board b = new Board(Games.ENGINE.viewFor(pos.state(), Games.P1), Games.CATALOG);
        Tempo t = Tempo.of(b, 1);
        assertEquals(0, t.endDrawsNear());
        assertEquals(engine.catalog.Stage.I, t.topStage());
        assertTrue(t.toThreshold().get(Games.P1) >= 15);
        assertEquals(b.view().eventDeckSize(), t.eventDeckSize());
    }
}
