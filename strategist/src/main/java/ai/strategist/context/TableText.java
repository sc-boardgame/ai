package ai.strategist.context;

import ai.brain.board.Board;
import ai.brain.board.BoardText;
import engine.query.RegroupingQuery;
import engine.state.Frame;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.Skirmish;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The situation as every player sees it, for the in-game chat. Nothing of the seat's own may get in
 * here: no hand, no face-down cards or orders, no Leadership card before all are revealed.
 */
public final class TableText {

    private TableText() {
    }

    public static String situation(Board b) {
        StringBuilder out = new StringBuilder(GameOptions.describe(b));
        out.append("Round ").append(b.state().flow().round()).append(". ").append(b.top().map(TableText::phase).orElse("")).append('\n').append(BoardText.render(b));
        for (PlayerId p : b.state().players().keySet().stream().sorted(Comparator.comparing(PlayerId::leader)).toList()) {
            Player pl = b.player(p);
            out.append(p.leader()).append(pl.eliminated() ? " is out of the game" : "").append(": +")
                    .append(RegroupingQuery.conquestPointsControlled(b.state(), b.catalog(), p)).append(" cp in the next Regrouping as things stand, buildings ")
                    .append(new TreeMap<>(pl.buildingLevels())).append(", modules ").append(new TreeMap<>(pl.moduleCounts()))
                    .append('\n').append(CardsInPlay.of(b, p));
        }
        long endDrawsNear = CardsInPlay.endDrawsNear(b);
        if (endDrawsNear > 0) {
            out.append("\"The End Draws Near\" cards on the table: ").append(endDrawsNear).append('\n');
        }
        if (b.top().orElse(null) instanceof Frame.BattleFrame f) {
            for (int i = 0; i < f.skirmishes().size(); i++) {
                Skirmish s = f.skirmishes().get(i);
                if (s.cardsRevealed()) {
                    out.append("Cards shown in skirmish ").append(i + 1).append(": ").append(f.attacker().leader()).append(' ').append(cards(b, s.attackerCards()))
                            .append("; ").append(f.defender().leader()).append(' ').append(cards(b, s.defenderCards())).append('\n');
                }
            }
        }
        return out.toString();
    }

    private static String cards(Board b, Skirmish.CardPlacement placed) {
        return Stream.concat(placed.standard().stream(), placed.reinforcement().stream()).map(id -> CardsInPlay.played(b.catalog(), id)).collect(Collectors.joining(" with "));
    }

    private static String phase(Frame top) {
        return switch (top) {
            case Frame.PlanningFrame _ -> "Planning Phase: the players place their orders face-down.";
            case Frame.ExecutionFrame f -> "Execution Phase, " + f.current().leader() + " to act.";
            case Frame.RegroupingFrame _ -> "Regrouping Phase.";
            case Frame.BattleFrame f -> "Battle on " + f.planet().name() + " area " + f.areaIndex() + ": " + f.attacker().leader() + " attacks "
                    + f.defender().leader() + ".";
            case Frame.GameOverFrame _ -> "The game is over.";
            default -> "";
        };
    }
}
