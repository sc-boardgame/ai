package ai.brain.belief;

import engine.state.CardId;
import engine.state.PlayerId;
import engine.view.RedactedEvent;
import org.pcollections.HashTreePMap;
import org.pcollections.HashTreePSet;
import org.pcollections.PMap;
import org.pcollections.PSet;

/**
 * The belief model's card knowledge (docs/architecture.md §5.5): which cards an opponent is known
 * to hold in hand, learned from public events — Combat cards recovered from the discard pile by a
 * Strategy card ({@code CombatCardsRecoveredByStrategy}) and technology cards announced on their
 * way to hand. A card stops being "known in hand" once the view shows it anywhere else, which the
 * determinizer checks against the view; this record only accumulates the positive facts.
 * Everything the view itself shows (discard piles, technology decks, play areas) is not repeated
 * here.
 */
public record CardKnowledge(PMap<PlayerId, PSet<CardId>> knownInHand) {

    public static final CardKnowledge NONE = new CardKnowledge(HashTreePMap.empty());

    public PSet<CardId> knownInHandOf(PlayerId player) {
        return knownInHand.getOrDefault(player, HashTreePSet.empty());
    }

    public CardKnowledge afterEvent(RedactedEvent event) {
        return switch (event) {
            case RedactedEvent.CombatCardsRecoveredByStrategy e -> plus(e.player(), e.cards());
            case RedactedEvent.TechnologyCardMovedToHand e when !e.hand().isEmpty() -> plus(e.owner(), e.hand());
            case RedactedEvent.TechnologyCardMovedToHandByEventCard e when !e.hand().isEmpty() -> plus(e.player(), e.hand());
            case RedactedEvent.CombatCardsDiscarded e -> minus(e.player(), e.cards());
            default -> this;
        };
    }

    private CardKnowledge plus(PlayerId player, PSet<CardId> cards) {
        return new CardKnowledge(knownInHand.plus(player, knownInHandOf(player).plusAll(cards)));
    }

    private CardKnowledge minus(PlayerId player, PSet<CardId> cards) {
        PSet<CardId> known = knownInHandOf(player);
        if (known.isEmpty()) {
            return this;
        }
        return new CardKnowledge(knownInHand.plus(player, known.minusAll(cards)));
    }
}
