package ai.strategist.client;

import ai.api.CallKind;
import ai.api.Json;
import ai.api.Plan;
import ai.api.SituationReport;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/**
 * {@link StrategistClient} over HTTP to the strategist container (docs/architecture.md §7.2,
 * §7.5): {@code POST /v1/situations}, {@code GET /v1/plans/wait}, {@code GET /v1/plans/latest}.
 * The only network I/O on the brain's side of the plan; every failure is logged and read as "no
 * plan" so a decision is never blocked by a dead sidecar beyond the long-poll's own timeout.
 */
public final class HttpStrategistClient implements StrategistClient {

    private final URI base;
    private final HttpClient http;

    public HttpStrategistClient(URI base) {
        this.base = base.toString().endsWith("/") ? base : URI.create(base + "/");
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public boolean submit(SituationReport report) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(base.resolve("v1/situations"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(2))
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(report))).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 202) {
                System.err.println("strategist: POST /v1/situations -> " + r.statusCode() + " " + r.body());
            }
            return r.statusCode() == 202;
        } catch (IOException e) {
            System.err.println("strategist unreachable: " + e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public Optional<Plan> await(String seat, long seq, CallKind kind, Duration timeout) {
        return get("v1/plans/wait?seat=" + seat + "&seq=" + seq + "&callKind=" + kind.wire() + "&timeoutMs=" + timeout.toMillis(),
                timeout.plusMillis(500));
    }

    @Override
    public Optional<Plan> latest(String seat) {
        return get("v1/plans/latest?seat=" + seat, Duration.ofSeconds(5));
    }

    private Optional<Plan> get(String path, Duration timeout) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(base.resolve(path)).timeout(timeout).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) {
                return Optional.of(Json.read(r.body(), Plan.class));
            }
            if (r.statusCode() != 204 && r.statusCode() != 404) {
                System.err.println("strategist: GET " + path + " -> " + r.statusCode());
            }
            return Optional.empty();
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("strategist: GET " + path + " failed: " + e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
