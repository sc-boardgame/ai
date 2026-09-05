package ai.strategist;

import ai.api.CallKind;
import ai.api.Json;
import ai.api.Plan;
import ai.api.Usage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * One journaled strategist response (docs/architecture.md §5.9, §5.6.1 {@code RecordedStrategist}):
 * keyed by {@code (gameId, seat, seq, callKind)}, holding the plan or the reason there was none.
 * Written and read as one JSON object per line.
 */
public record Recording(String gameId, String seat, long seq, CallKind callKind, Optional<Plan> plan, String reason, Usage usage) {

    public static String key(String gameId, String seat, long seq, CallKind callKind) {
        return gameId + "#" + seat + "#" + seq + "#" + callKind.wire();
    }

    public String key() {
        return key(gameId, seat, seq, callKind);
    }

    public PlanResponse response() {
        return plan.<PlanResponse>map(PlanResponse.Planned::new).orElseGet(() -> new PlanResponse.NoPlan(reason, usage));
    }

    public static Recording of(PlanRequest request, PlanResponse response) {
        var r = request.report();
        return switch (response) {
            case PlanResponse.Planned p -> new Recording(r.gameId(), r.seat(), r.seq(), r.callKind(), Optional.of(p.plan()), "", p.usage());
            case PlanResponse.NoPlan n -> new Recording(r.gameId(), r.seat(), r.seq(), r.callKind(), Optional.empty(), n.reason(), n.usage());
        };
    }

    public String toJsonLine() {
        return Json.write(this);
    }

    public static Recording fromJsonLine(String line) {
        return Json.read(line, Recording.class);
    }

    /** Reads every non-blank line of a JSON-lines recording. */
    public static List<Recording> readAll(Reader reader) {
        List<Recording> out = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(reader)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (!line.isBlank()) {
                    out.add(fromJsonLine(line));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
