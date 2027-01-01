package ai.strategist;

import ai.api.Usage;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Meters provider usage per game and seat (docs/architecture.md §5.6.1 "Budget and accounting")
 * and answers whether a game's token cap is reached. Thread-safe; totals only grow.
 */
public final class TokenMeter {

    /** The part of the cap that the chat may use, and what it may use without a cap. */
    private static final int TALK_SHARE = 4;
    private static final long TALK_WITHOUT_CAP = 500_000;

    private final long capPerGame;
    private final long spentBefore;
    private final Map<String, Usage> byGame = new ConcurrentHashMap<>();
    private final Map<String, Usage> bySeat = new ConcurrentHashMap<>();
    private final Map<String, Integer> callsBySeat = new ConcurrentHashMap<>();
    private final Map<String, Usage> talkByGame = new ConcurrentHashMap<>();
    private final Map<String, Usage> byModel = new ConcurrentHashMap<>();

    /** {@code capPerGame <= 0} means no cap. */
    public TokenMeter(long capPerGame) {
        this(capPerGame, 0);
    }

    /** {@code spentBefore}: what the game had used when this process started. */
    public TokenMeter(long capPerGame, long spentBefore) {
        this.capPerGame = capPerGame;
        this.spentBefore = spentBefore;
    }

    public void add(String gameId, String seat, Usage usage) {
        byGame.merge(gameId, usage, Usage::plus);
        bySeat.merge(gameId + "#" + seat, usage, Usage::plus);
        callsBySeat.merge(gameId + "#" + seat, 1, Integer::sum);
        if (usage.total() > 0) {
            byModel.merge(usage.model(), usage, Usage::plus);
        }
    }

    /** What the chat cost, on top of having been {@link #add added}. */
    public void addTalk(String gameId, Usage usage) {
        talkByGame.merge(gameId, usage, Usage::plus);
    }

    /** Whether the chat has used up its share. */
    public boolean talkedOut(String gameId) {
        return talkByGame.getOrDefault(gameId, Usage.NONE).counted() >= (capPerGame > 0 ? capPerGame / TALK_SHARE : TALK_WITHOUT_CAP);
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
        return capPerGame > 0 && spentBefore + game(gameId).counted() >= capPerGame;
    }

    /** What counts towards the cap, including what was used before this process started. For a process that plays one game. */
    public long spent() {
        return spentBefore + total().counted();
    }

    /** Everything metered, summed. */
    public Usage total() {
        return byGame.values().stream().reduce(Usage.NONE, Usage::plus);
    }
}
