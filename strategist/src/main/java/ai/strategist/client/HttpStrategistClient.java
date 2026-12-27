package ai.strategist.client;

import ai.api.GameReview;
import ai.api.Json;
import ai.api.Plan;
import ai.api.SituationReport;
import ai.api.TableTalk;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * {@link StrategistClient} over HTTP to the strategist container (docs/architecture.md §7.2,
 * §7.5): {@code POST /v1/situations}, then {@code GET /v1/plans/wait}. The only network I/O on the
 * brain's side of the plan; a dead sidecar never blocks a decision beyond the caller's patience.
 */
public final class HttpStrategistClient implements StrategistClient {

    private final URI base;
    private final HttpClient http;

    public HttpStrategistClient(URI base) {
        this.base = base.toString().endsWith("/") ? base : URI.create(base + "/");
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public Answer ask(SituationReport report, Duration patience) {
        long deadline = System.nanoTime() + patience.toNanos();
        try {
            HttpResponse<String> posted = http.send(HttpRequest.newBuilder(base.resolve("v1/situations"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(2))
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(report))).build(), HttpResponse.BodyHandlers.ofString());
            if (posted.statusCode() != 202) {
                return Answer.none(reason(posted));
            }
            long left = Math.max(0, (deadline - System.nanoTime()) / 1_000_000);
            HttpResponse<String> answer = http.send(HttpRequest.newBuilder(base.resolve("v1/plans/wait?seat=" + report.seat()
                            + "&seq=" + report.seq() + "&callKind=" + report.callKind().wire() + "&timeoutMs=" + left))
                    .timeout(Duration.ofMillis(left + 500)).GET().build(), HttpResponse.BodyHandlers.ofString());
            return answer.statusCode() == 200 ? Answer.of(Json.read(answer.body(), Plan.class)) : Answer.none(reason(answer));
        } catch (IOException | IllegalArgumentException e) {
            return Answer.none("the planner in the AI's pod does not answer: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Answer.none("interrupted");
        }
    }

    @Override
    public GameReview.Answer review(GameReview review, Duration patience) {
        try {
            HttpResponse<String> answer = http.send(HttpRequest.newBuilder(base.resolve("v1/review"))
                    .header("Content-Type", "application/json").timeout(patience)
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(review))).build(), HttpResponse.BodyHandlers.ofString());
            return answer.statusCode() == 200 ? Json.read(answer.body(), GameReview.Answer.class) : GameReview.Answer.none(reason(answer));
        } catch (IOException | IllegalArgumentException e) {
            return GameReview.Answer.none("the planner in the AI's pod does not answer: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return GameReview.Answer.none("interrupted");
        }
    }

    @Override
    public TableTalk.Answer talk(TableTalk talk, Duration patience) {
        try {
            HttpResponse<String> answer = http.send(HttpRequest.newBuilder(base.resolve("v1/chat"))
                    .header("Content-Type", "application/json").timeout(patience)
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(talk))).build(), HttpResponse.BodyHandlers.ofString());
            return answer.statusCode() == 200 ? Json.read(answer.body(), TableTalk.Answer.class) : TableTalk.Answer.none(reason(answer));
        } catch (IOException | IllegalArgumentException e) {
            return TableTalk.Answer.none("the planner in the AI's pod does not answer: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TableTalk.Answer.none("interrupted");
        }
    }

    private static String reason(HttpResponse<String> response) {
        try {
            if (Json.read(response.body(), Map.class).get("reason") instanceof String reason) {
                return reason;
            }
        } catch (IllegalArgumentException e) {
            // Not the API's own answer; the status has to do.
        }
        return "the planner answered " + response.statusCode();
    }
}
