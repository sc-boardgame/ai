package ai.strategist;

import ai.api.Usage;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Meters provider usage per game and seat (docs/architecture.md §5.6.1 "Budget and accounting")
 * and answers whether a game's token cap is reached. Thread-safe; totals only grow.
 */
public final class TokenMeter {

    private final long capPerGame;
    private final Map<String, Usage> byGame = new ConcurrentHashMap<>();
    private final Map<String, Usage> bySeat = new ConcurrentHashMap<>();
    private final Map<String, Integer> callsBySeat = new ConcurrentHashMap<>();
    private final Map<String, Usage> byModel = new ConcurrentHashMap<>();

    /** {@code capPerGame <= 0} means no cap. */
    public TokenMeter(long capPerGame) {
        this.capPerGame = capPerGame;
    }

    public void add(String gameId, String seat, Usage usage) {
        byGame.merge(gameId, usage, Usage::plus);
        bySeat.merge(gameId + "#" + seat, usage, Usage::plus);
        callsBySeat.merge(gameId + "#" + seat, 1, Integer::sum);
        if (usage.total() > 0) {
            byModel.merge(usage.model(), usage, Usage::plus);
        }
    }

    /** Usage per model id, for pricing. */
    public Map<String, Usage> byModel() {
        return Map.copyOf(byModel);
    }

    public Usage game(String gameId) {
        return byGame.getOrDefault(gameId, Usage.NONE);
    }

    public Usage seat(String gameId, String seat) {
        return bySeat.getOrDefault(gameId + "#" + seat, Usage.NONE);
    }

    public int calls(String gameId, String seat) {
        return callsBySeat.getOrDefault(gameId + "#" + seat, 0);
    }

    public long cap() {
        return capPerGame;
    }

    /** Whether the game has spent its cap; never true without a cap. */
    public boolean exhausted(String gameId) {
        return capPerGame > 0 && game(gameId).counted() >= capPerGame;
    }

    /** Everything metered, summed. */
    public Usage total() {
        return byGame.values().stream().reduce(Usage.NONE, Usage::plus);
    }
}
