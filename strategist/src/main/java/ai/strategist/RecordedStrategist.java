package ai.strategist;

import java.io.Reader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Replays journaled responses keyed by {@code (gameId, seat, seq, callKind)}
 * (docs/architecture.md §5.6.1): the adapter for tests, arena regression runs and game replays. A
 * situation with no recording gets {@code NoPlan("not recorded")}, so a replay never blocks.
 */
public final class RecordedStrategist implements Strategist {

    private final Map<String, Recording> recordings = new LinkedHashMap<>();

    public RecordedStrategist(List<Recording> recordings) {
        for (Recording r : recordings) {
            this.recordings.put(r.key(), r);
        }
    }

    public static RecordedStrategist empty() {
        return new RecordedStrategist(List.of());
    }

    public static RecordedStrategist read(Reader reader) {
        return new RecordedStrategist(Recording.readAll(reader));
    }

    public int size() {
        return recordings.size();
    }

    @Override
    public CompletableFuture<PlanResponse> plan(PlanRequest request) {
        var r = request.report();
        Recording found = recordings.get(Recording.key(r.gameId(), r.seat(), r.seq(), r.callKind()));
        return CompletableFuture.completedFuture(found == null ? PlanResponse.NoPlan.of("not recorded") : found.response());
    }

    @Override
    public String name() {
        return "recorded";
    }
}
