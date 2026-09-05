package ai.brain.belief;

import ai.brain.board.Board;
import engine.catalog.EventCardDef;
import engine.catalog.EventCardKind;
import engine.catalog.Stage;
import engine.query.WinQuery;
import engine.state.EventCard;
import engine.state.EventCardId;
import engine.state.EventCardLocation;
import engine.state.PlayerId;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The belief model's tempo facts (docs/architecture.md §5.5): how many "The End Draws Near" cards
 * are in the common play area ({@code WIN-BG-070}), the stage the top of the Event deck is most
 * likely in ({@code WIN-BG-060}; estimated from the deck's stage composition minus the cards seen),
 * each player's conquest points and pace per round, and the distance to the Normal-Victory
 * threshold ({@code WIN-BG-020}, {@code WIN-BG-110}).
 */
public record Tempo(int endDrawsNear, Stage topStage, int eventDeckSize, Map<PlayerId, Integer> conquestPoints,
                    Map<PlayerId, Double> pace, Map<PlayerId, Integer> toThreshold) {

    public static Tempo of(Board b, int round) {
        int end = 0;
        Map<Stage, Integer> seen = new EnumMap<>(Stage.class);
        for (EventCard card : b.state().eventCards().values()) {
            EventCardDef def = b.catalog().eventCards().get(card.id());
            if (def == null) {
                continue;
            }
            if (card.location() instanceof EventCardLocation.InCommonPlayArea && def.kind() == EventCardKind.END_DRAWS_NEAR) {
                end++;
            }
            seen.merge(def.stage(), 1, Integer::sum);
        }
        Map<Stage, Integer> total = new EnumMap<>(Stage.class);
        for (Map.Entry<EventCardId, EventCardDef> e : b.catalog().eventCards().entrySet()) {
            total.merge(e.getValue().stage(), 1, Integer::sum);
        }
        int players = b.state().players().size();
        int removedPerStage = b.catalog().eventDeckRemovalCounts().getOrDefault(players, 0);
        int remainingI = Math.max(0, total.getOrDefault(Stage.I, 0) - removedPerStage - seen.getOrDefault(Stage.I, 0));
        int remainingII = Math.max(0, total.getOrDefault(Stage.II, 0) - removedPerStage - seen.getOrDefault(Stage.II, 0));
        int deck = b.view().eventDeckSize();
        Stage top = remainingI > 0 && deck > remainingII ? Stage.I : remainingII > 0 ? Stage.II : Stage.III;
        Map<PlayerId, Integer> cp = new LinkedHashMap<>();
        Map<PlayerId, Double> pace = new LinkedHashMap<>();
        Map<PlayerId, Integer> gap = new LinkedHashMap<>();
        for (PlayerId p : b.state().players().keySet()) {
            int points = b.conquestPoints(p);
            cp.put(p, points);
            pace.put(p, points / (double) Math.max(1, round));
            gap.put(p, WinQuery.normalVictoryThreshold(b.state(), b.catalog(), p) - points);
        }
        return new Tempo(end, top, deck, cp, pace, gap);
    }
}
