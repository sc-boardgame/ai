package ai.strategist.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.GameReview;
import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Notebook;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.SituationReport;
import ai.api.TableTalk;
import ai.api.Usage;
import ai.strategist.BudgetedStrategist;
import ai.strategist.PlanRequest;
import ai.strategist.RecordedStrategist;
import ai.strategist.Recording;
import ai.strategist.TokenMeter;
import ai.strategist.plan.Scheduler;
import ai.strategist.fixtures.Reports;
import ai.strategist.client.HttpStrategistClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** S5 done-when: the app runs in process with a recorded strategist; a situation is posted and its plan long-polled. */
class StrategistServerTest {

    private final HttpClient http = HttpClient.newHttpClient();
    private StrategistServer server;
    private TokenMeter meter;
    private final List<GameReview> reviewed = new ArrayList<>();
    private static final NoteChange CHANGE = new NoteChange(NoteChange.Action.CONFIRM, 7, 0, "", Notebook.Scope.ANY, "", "round 2");

    @BeforeEach
    void start() throws Exception {
        SituationReport recorded = Reports.report("player1", 42, CallKind.DEEP);
        Plan plan = new Plan("player1", 42, CallKind.DEEP, recorded.assumptions(), Reports.roundPlan(),
                new Usage("claude-opus-5", 9000, 12000, 0, 800), "req_rec");
        RecordedStrategist strategist = new RecordedStrategist(List.of(
                new Recording("game-1", "player1", 42, CallKind.DEEP, Optional.of(plan), "", plan.usage()),
                new Recording("game-1", "player1", 43, CallKind.REPAIR, Optional.empty(), "refusal", new Usage("claude-sonnet-5", 500, 0, 0, 3))));
        meter = new TokenMeter(1_000_000);
        Scheduler scheduler = new Scheduler(new BudgetedStrategist(strategist, meter), PlanRequest::of);
        server = new StrategistServer(scheduler, r -> {
            reviewed.add(r);
            return GameReview.Answer.of(List.of(CHANGE));
        }, t -> new TableTalk.Answer("heard " + t.chat().size(), "", "", false), new Metrics(scheduler, meter), 0);
        server.start();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(server.uri().resolve(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(server.uri().resolve(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theChatIsAnsweredOverHttp() throws Exception {
        TableTalk talk = new TableTalk("game-1", "player1", "AI", List.of("player2"), List.of(),
                new TableTalk.Table(true, Map.of("player1", "KERRIGAN", "player2", "RAYNOR"), "board", ""), "",
                List.of(new TableTalk.Line("player2", false, true, "hi")), List.of(), false);
        assertEquals("heard 1", new HttpStrategistClient(server.uri()).talk(talk, Duration.ofSeconds(2)).say());
        assertEquals(400, post("v1/chat", "{\"nonsense\":1}").statusCode());
        assertEquals(405, get("v1/chat").statusCode());
    }

    @Test
    void postASituationThenLongPollItsPlan() throws Exception {
        SituationReport report = Reports.report("player1", 42, CallKind.DEEP);
        HttpResponse<String> accepted = post("v1/situations", Json.write(report));
        assertEquals(202, accepted.statusCode(), accepted.body());
        assertTrue(accepted.body().contains("\"status\":\"accepted\""), accepted.body());
        HttpResponse<String> again = post("v1/situations", Json.write(report));
        assertEquals(202, again.statusCode());
        assertTrue(again.body().contains("\"status\":\"known\""), "idempotent on seat, seq and call kind");

        HttpResponse<String> plan = get("v1/plans/wait?seat=player1&seq=42&callKind=deep&timeoutMs=5000");
        assertEquals(200, plan.statusCode(), plan.body());
        Plan decoded = Json.read(plan.body(), Plan.class);
        assertEquals(Reports.roundPlan(), decoded.plan());
        assertEquals("req_rec", decoded.providerRequestId());

        HttpResponse<String> latest = get("v1/plans/latest?seat=player1");
        assertEquals(200, latest.statusCode());
        assertEquals(decoded, Json.read(latest.body(), Plan.class));
        assertEquals(404, get("v1/plans/latest?seat=player2").statusCode());

        // A situation the recording answers with a refusal: the long-poll says so, tokens are metered.
        SituationReport refused = Reports.report("player1", 43, CallKind.REPAIR).withPriority(Priority.URGENT, 8000);
        assertEquals(202, post("v1/situations", Json.write(refused)).statusCode());
        HttpResponse<String> none = get("v1/plans/wait?seat=player1&seq=43&callKind=repair&timeoutMs=2000");
        assertEquals(404, none.statusCode());
        assertEquals("{\"reason\":\"refusal\"}", none.body());
        assertEquals("refusal", new HttpStrategistClient(server.uri()).ask(refused, Duration.ofSeconds(2)).why());
        // Never posted: an answer all the same.
        long t0 = System.nanoTime();
        assertEquals(404, get("v1/plans/wait?seat=player1&seq=99&callKind=deep&timeoutMs=50").statusCode());
        assertTrue(System.nanoTime() - t0 < 2_000_000_000L);

        assertEquals(200, get("healthz").statusCode());
        String metrics = get("metrics").body();
        assertTrue(metrics.contains("sc_strategist_plans_total 1"), metrics);
        assertTrue(metrics.contains("sc_strategist_no_plan_total 1"), metrics);
        assertTrue(metrics.contains("sc_strategist_tokens_total{class=\"cache_read\"} 12000"), metrics);
        // opus: 9000*5 + 12000*0.5 + 800*25 = 71000 µ$; sonnet: 500*2 + 3*10 = 1030 µ$.
        assertTrue(metrics.contains("sc_strategist_cost_usd 0.072030"), metrics);
        assertEquals(22303, meter.total().total());
    }

    @Test
    void aFinishedGameIsLookedBackAt() throws Exception {
        GameReview review = new GameReview("game-1", "player1", "KERRIGAN", List.of("RAYNOR"), true, "=== Round 1", Notebook.EMPTY);
        HttpStrategistClient client = new HttpStrategistClient(server.uri());
        assertEquals(GameReview.Answer.of(List.of(CHANGE)), client.review(review, Duration.ofSeconds(5)));
        assertEquals(List.of(review), reviewed);
        assertEquals(400, post("v1/review", "{\"seat\":1}").statusCode());
        assertEquals(405, get("v1/review").statusCode());
        server.close();
        assertTrue(client.review(review, Duration.ofSeconds(1)).why().contains("does not answer"));
    }

    @Test
    void theNotebookIsReadFromAFile() throws Exception {
        assertEquals(Notebook.EMPTY, Main.notebook(Map.of()));
        assertEquals(Notebook.EMPTY, Main.notebook(Map.of("SC_NOTEBOOK", "/no/such/file")));
        java.nio.file.Path file = java.nio.file.Files.createTempFile("notebook", ".json");
        Notebook notebook = new Notebook(List.of(new Notebook.Note(1, "battles", Notebook.Scope.ANY, "Attack last.", 2, 0, false, false)));
        java.nio.file.Files.writeString(file, Json.write(notebook));
        assertEquals(notebook, Main.notebook(Map.of("SC_NOTEBOOK", file.toString())));
        java.nio.file.Files.writeString(file, "{");
        assertEquals(Notebook.EMPTY, Main.notebook(Map.of("SC_NOTEBOOK", file.toString())));
    }

    @Test
    void malformedAndBadRequestsAreRefused() throws Exception {
        assertEquals(400, post("v1/situations", "{\"seat\":1}").statusCode());
        assertEquals(405, get("v1/situations").statusCode());
        assertEquals(400, get("v1/plans/wait?seat=player1").statusCode());
        assertEquals(400, get("v1/plans/latest").statusCode());
        assertEquals(Map.of("seat", "player 1", "seq", "4"), StrategistServer.query(URI.create("http://x/y?seat=player%201&seq=4&bare")));
    }

    @Test
    void mainBuildsTheAdapterChainFromTheEnvironment() throws Exception {
        TokenMeter m = new TokenMeter(10);
        assertEquals("null", Main.strategist(Map.of("SC_STRATEGIST_MODE", "null"), m).name());
        java.nio.file.Path file = java.nio.file.Files.createTempFile("recording", ".jsonl");
        java.nio.file.Files.writeString(file, new Recording("g", "player1", 1, CallKind.DEEP, Optional.empty(), "x", Usage.NONE).toJsonLine() + "\n");
        assertEquals("recorded", Main.strategist(Map.of("SC_STRATEGIST_MODE", "recorded", "SC_RECORDING", file.toString()), m).name());
        assertEquals("Claude", Main.strategist(Map.of("ANTHROPIC_API_KEY", "k"), m).name());
        assertEquals("OpenAI", Main.strategist(Map.of("SC_STRATEGIST_MODE", "openai", "OPENAI_API_KEY", "k"), m).name());
        assertEquals("Gemini", Main.strategist(Map.of("SC_STRATEGIST_MODE", "gemini", "GEMINI_API_KEY", "k"), m).name());
        assertEquals("SC_STRATEGIST_MODE=openai needs OPENAI_API_KEY", assertThrows(IllegalArgumentException.class,
                () -> Main.strategist(Map.of("SC_STRATEGIST_MODE", "openai", "ANTHROPIC_API_KEY", "k"), m)).getMessage());
        assertThrows(IllegalArgumentException.class, () -> Main.strategist(Map.of("SC_STRATEGIST_MODE", "nobody"), m));
        assertEquals(Metrics.costUsd(new Usage("claude-opus-5", 1_000_000, 0, 0, 0)), 5.0, 1e-9);
        assertEquals(Metrics.costUsd(new Usage("claude-haiku-4-5", 0, 0, 0, 1_000_000)), 5.0, 1e-9);
    }
}
