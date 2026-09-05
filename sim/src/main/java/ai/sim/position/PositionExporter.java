package ai.sim.position;

import ai.brain.journal.DecisionRecord;
import ai.sim.GameRecord;
import java.util.Optional;

/**
 * Turns one journaled decision of an arena game into a {@link Position} that expects the same
 * command kind (and, for a placement, the same order type and planet) — the "any journal record can
 * be exported as a position test" of docs/architecture.md §5.9.
 */
public final class PositionExporter {

    private PositionExporter() {
    }

    public static Position export(GameRecord game, DecisionRecord decision, String name, String bot) {
        String command = decision.command();
        String kind = command.substring(0, command.indexOf('['));
        Optional<String> type = Optional.empty();
        Optional<String> planet = Optional.empty();
        if (kind.equals("PlaceOrder")) {
            type = between(command, "type=", ",");
            planet = between(command, "planet=PlanetId[name=", "]");
        }
        return new Position(name, game.seed(), game.ruleset().broodWar(), "NONE", (int) decision.seq(),
                decision.seat().leader(), bot,
                new Position.Expectation(kind, type, planet, Optional.empty(), Optional.empty()));
    }

    private static Optional<String> between(String s, String start, String end) {
        int i = s.indexOf(start);
        if (i < 0) {
            return Optional.empty();
        }
        int j = s.indexOf(end, i + start.length());
        return j < 0 ? Optional.empty() : Optional.of(s.substring(i + start.length(), j));
    }
}
