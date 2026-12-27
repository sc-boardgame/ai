package ai.strategist.app;

import ai.api.CallKind;
import ai.api.GameReview;
import ai.api.Json;
import ai.api.Plan;
import ai.api.SituationReport;
import ai.api.TableTalk;
import ai.strategist.plan.Scheduler;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * The brain ↔ strategist API of docs/architecture.md §7.5 on the JDK's HTTP server:
 * {@code POST /v1/situations} (202; idempotent on seat, seq and call kind; a newer situation
 * cancels an older one of the same kind; urgent pre-empts background), {@code GET
 * /v1/plans/wait?seat=&seq=&callKind=&timeoutMs=} (the long-poll: 200 with the plan, or 404 with the reason there is none),
 * {@code GET /v1/plans/latest?seat=} (200 or 404), {@code POST /v1/review} (200 once the finished game has been looked back at),
 * {@code POST /v1/chat} (200 with what to say in the in-game chat),
 * {@code GET /healthz} and {@code GET /metrics}.
 * Handlers run on virtual threads so long-polls do not starve each other. Inside a pod there is no
 * auth (§7.5).
 */
public final class StrategistServer implements AutoCloseable {

    private final Scheduler scheduler;
    private final Function<GameReview, GameReview.Answer> reviewer;
    private final Function<TableTalk, TableTalk.Answer> talker;
    private final Metrics metrics;
    private final HttpServer server;

    public StrategistServer(Scheduler scheduler, Function<GameReview, GameReview.Answer> reviewer,
                            Function<TableTalk, TableTalk.Answer> talker, Metrics metrics, int port) throws IOException {
        this.scheduler = scheduler;
        this.reviewer = reviewer;
        this.talker = talker;
        this.metrics = metrics;
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/situations", this::situations);
        server.createContext("/v1/plans/wait", this::wait);
        server.createContext("/v1/plans/latest", this::latest);
        server.createContext("/v1/review", this::review);
        server.createContext("/v1/chat", this::chat);
        server.createContext("/healthz", ex -> respond(ex, 200, "application/json", "{\"ok\":true}"));
        server.createContext("/metrics", ex -> respond(ex, 200, "text/plain; version=0.0.4", metrics.render()));
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + port() + "/");
    }

    @Override
    public void close() {
        server.stop(0);
        scheduler.close();
    }

    private void situations(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("POST")) {
            respond(ex, 405, "text/plain", "POST only");
            return;
        }
        SituationReport report;
        try {
            report = Json.read(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), SituationReport.class);
        } catch (IllegalArgumentException e) {
            respond(ex, 400, "application/json", "{\"error\":" + Json.write(e.getMessage()) + "}");
            return;
        }
        Scheduler.Outcome outcome = scheduler.submit(report);
        switch (outcome) {
            case Scheduler.Outcome.Accepted a -> respond(ex, 202, "application/json", "{\"key\":" + Json.write(a.key()) + ",\"status\":\"accepted\"}");
            case Scheduler.Outcome.Duplicate d -> respond(ex, 202, "application/json", "{\"key\":" + Json.write(d.key()) + ",\"status\":\"known\"}");
            case Scheduler.Outcome.Rejected r -> respond(ex, 429, "application/json",
                    "{\"key\":" + Json.write(r.key()) + ",\"status\":\"rejected\",\"reason\":" + Json.write(r.reason()) + "}");
        }
    }

    private void wait(HttpExchange ex) throws IOException {
        Map<String, String> q = query(ex.getRequestURI());
        try {
            String seat = require(q, "seat");
            long seq = Long.parseLong(require(q, "seq"));
            CallKind kind = CallKind.fromWire(require(q, "callKind"));
            long timeoutMs = Math.min(Long.parseLong(q.getOrDefault("timeoutMs", "0")), 120_000);
            Optional<Plan> plan = scheduler.await(seat, seq, kind, Duration.ofMillis(timeoutMs));
            if (plan.isPresent()) {
                respond(ex, 200, "application/json", Json.write(plan.get()));
            } else {
                String why = scheduler.whyNoPlan(seat, seq, kind);
                System.out.println("ai-strategist: no " + kind.wire() + " plan for " + seat + ": " + why);
                respond(ex, 404, "application/json", "{\"reason\":" + Json.write(why) + "}");
            }
        } catch (IllegalArgumentException e) {
            respond(ex, 400, "application/json", "{\"error\":" + Json.write(e.getMessage()) + "}");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            respond(ex, 404, "application/json", "{\"reason\":\"the planner is stopping\"}");
        }
    }

    private void latest(HttpExchange ex) throws IOException {
        Map<String, String> q = query(ex.getRequestURI());
        String seat = q.get("seat");
        if (seat == null) {
            respond(ex, 400, "application/json", "{\"error\":\"seat required\"}");
            return;
        }
        Optional<Plan> plan = scheduler.latest(seat);
        if (plan.isPresent()) {
            respond(ex, 200, "application/json", Json.write(plan.get()));
        } else {
            respond(ex, 404, "application/json", "{\"error\":\"no plan for " + seat + "\"}");
        }
    }

    private void review(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("POST")) {
            respond(ex, 405, "text/plain", "POST only");
            return;
        }
        GameReview review;
        try {
            review = Json.read(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), GameReview.class);
        } catch (IllegalArgumentException e) {
            respond(ex, 400, "application/json", "{\"error\":" + Json.write(e.getMessage()) + "}");
            return;
        }
        GameReview.Answer answer = reviewer.apply(review);
        System.out.println("ai-strategist: looked back at the game: " + (answer.answered() ? answer.changes().size() + " changes" : answer.why()));
        respond(ex, 200, "application/json", Json.write(answer));
    }

    private void chat(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("POST")) {
            respond(ex, 405, "text/plain", "POST only");
            return;
        }
        TableTalk talk;
        try {
            talk = Json.read(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), TableTalk.class);
        } catch (IllegalArgumentException e) {
            respond(ex, 400, "application/json", "{\"error\":" + Json.write(e.getMessage()) + "}");
            return;
        }
        TableTalk.Answer answer = talker.apply(talk);
        if (!answer.why().isEmpty()) {
            System.out.println("ai-strategist: nothing said in the chat: " + answer.why());
        }
        respond(ex, 200, "application/json", Json.write(answer));
    }

    private static String require(Map<String, String> q, String key) {
        String v = q.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(key + " required");
        }
        return v;
    }

    static Map<String, String> query(URI uri) {
        Map<String, String> out = new HashMap<>();
        String raw = uri.getRawQuery();
        if (raw == null) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static void respond(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", contentType + (contentType.contains("charset") ? "" : "; charset=utf-8"));
        ex.sendResponseHeaders(status, bytes.length);
        try (var out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
