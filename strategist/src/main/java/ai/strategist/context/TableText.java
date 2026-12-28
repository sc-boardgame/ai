package ai.strategist.context;

import ai.brain.board.Board;
import ai.brain.board.BoardText;
import engine.catalog.CardDef;
import engine.query.RegroupingQuery;
import engine.state.Frame;
import engine.state.Player;
import engine.state.PlayerId;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The situation as every player sees it, for the in-game chat. Nothing of the seat's own may get in
 * here: no cards, no face-down orders, no Leadership card before all are revealed.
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
                    .append(", technologies in play ").append(pl.playAreaTechnologies().stream().map(id -> b.catalog().cards().get(id))
                            .map(c -> c instanceof CardDef.TechnologyCard t ? t.techName() : "").filter(t -> !t.isEmpty()).sorted().collect(Collectors.toList()))
                    .append('\n');
        }
        return out.toString();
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
