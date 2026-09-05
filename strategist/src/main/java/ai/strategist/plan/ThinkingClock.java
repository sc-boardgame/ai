package ai.strategist.plan;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * The thinking clock of docs/architecture.md §5.11: a budget of blocking time per round and per
 * game. Wait modes 2 and 3 draw on it; when a round's or the game's budget is spent, only modes 0
 * and 1 remain. Presets follow the pacing profiles the humans pick when creating a game.
 */
public final class ThinkingClock {

    private final Duration perRound;
    private final Duration perGame;
    private final Map<Integer, Duration> spentByRound = new HashMap<>();
    private Duration spentInGame = Duration.ZERO;

    public ThinkingClock(Duration perRound, Duration perGame) {
        this.perRound = perRound;
        this.perGame = perGame;
    }

    /** Hard tier defaults: 60 s per round, 6 min per game. */
    public static ThinkingClock normal() {
        return new ThinkingClock(Duration.ofSeconds(60), Duration.ofMinutes(6));
    }

    public static ThinkingClock fast() {
        return new ThinkingClock(Duration.ofSeconds(15), Duration.ofMinutes(2));
    }

    public static ThinkingClock deliberate() {
        return new ThinkingClock(Duration.ofSeconds(120), Duration.ofMinutes(15));
    }

    public static ThinkingClock named(String name) {
        return switch (name == null ? "normal" : name.toLowerCase()) {
            case "fast" -> fast();
            case "deliberate" -> deliberate();
            default -> normal();
        };
    }

    /** Blocking time still available in {@code round}: the smaller of the round's and the game's remainder. */
    public synchronized Duration remaining(int round) {
        Duration round_ = perRound.minus(spentByRound.getOrDefault(round, Duration.ZERO));
        Duration game = perGame.minus(spentInGame);
        Duration min = round_.compareTo(game) < 0 ? round_ : game;
        return min.isNegative() ? Duration.ZERO : min;
    }

    public synchronized void spend(int round, Duration blocked) {
        spentByRound.merge(round, blocked, Duration::plus);
        spentInGame = spentInGame.plus(blocked);
    }

    public synchronized Duration spentInGame() {
        return spentInGame;
    }
}
