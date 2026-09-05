package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.journal.DecisionRecord;
import ai.brain.journal.InMemoryJournal;
import ai.brain.router.Cluster;
import com.sun.net.httpserver.HttpServer;
import engine.state.PlayerId;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** docs/implementation-plan.md D4: the §7.4 metrics, scraped over HTTP in the Prometheus text format. */
class MetricsTest {

    private static final PlayerId SEAT = new PlayerId("player2");

    private static DecisionRecord decision(Cluster cluster, String provider, long wallNanos) {
        return new DecisionRecord(SEAT, 1, 1, cluster, provider, "Cmd", List.of(), Optional.empty(), wallNanos);
    }

    private static Metrics.Source source(boolean connected, Duration age, int rejections) {
        return new Metrics.Source() {
            @Override
            public boolean streamConnected() {
                return connected;
            }

            @Override
            public Duration lastEventAge() {
                return age;
            }

            @Override
            public int rejections() {
                return rejections;
            }
        };
    }

    @Test
    void countsDecisionsByClusterAndProviderAndForwardsToTheJournal() {
        InMemoryJournal inner = new InMemoryJournal();
        Metrics metrics = new Metrics("player2", inner);
        metrics.record(decision(Cluster.PLANNING_PLACE_ORDER, "playbook", 20_000_000L));
        metrics.record(decision(Cluster.PLANNING_PLACE_ORDER, "playbook", 300_000_000L));
        metrics.record(decision(Cluster.MOBILIZE_MOVE_UNITS, "tactician.mobilize[HOLD]", 1_500_000_000L));

        assertEquals(3, inner.records().size());
        assertEquals(3, metrics.decisionCount());

        String text = metrics.render(source(true, Duration.ofSeconds(3), 0));
        assertTrue(text.contains("bot_decisions_total{seat=\"player2\",cluster=\"PLANNING_PLACE_ORDER\",provider=\"playbook\"} 2\n"), text);
        assertTrue(text.contains("bot_decisions_total{seat=\"player2\",cluster=\"MOBILIZE_MOVE_UNITS\",provider=\"tactician.mobilize[HOLD]\"} 1\n"), text);
        // 0.02 s and 0.3 s fall at or below 0.5; the 1.5 s decision only at or below 2.5.
        assertTrue(text.contains("bot_decision_seconds_bucket{seat=\"player2\",le=\"0.5\"} 2\n"), text);
        assertTrue(text.contains("bot_decision_seconds_bucket{seat=\"player2\",le=\"2.5\"} 3\n"), text);
        assertTrue(text.contains("bot_decision_seconds_bucket{seat=\"player2\",le=\"+Inf\"} 3\n"), text);
        assertTrue(text.contains("bot_decision_seconds_count{seat=\"player2\"} 3\n"), text);
        assertTrue(text.contains("bot_decision_seconds_sum{seat=\"player2\"} 1.8"), text);
        assertTrue(text.contains("bot_rejections_total{seat=\"player2\"} 0\n"), text);
        assertTrue(text.contains("bot_stream_connected{seat=\"player2\"} 1\n"), text);
        assertTrue(text.contains("bot_last_event_age_seconds{seat=\"player2\"} 3.0\n"), text);
        assertTrue(text.contains("bot_stalled{seat=\"player2\"} 0\n"), text);
    }

    @Test
    void stallIsSilenceOnAConnectedStream() {
        Metrics metrics = new Metrics("player1", ai.brain.journal.Journal.NONE, Duration.ofSeconds(60));
        assertTrue(metrics.render(source(true, Duration.ofSeconds(61), 2)).contains("bot_stalled{seat=\"player1\"} 1\n"));
        assertTrue(metrics.render(source(true, Duration.ofSeconds(61), 2)).contains("bot_rejections_total{seat=\"player1\"} 2\n"));
        // A disconnected stream is a health failure, not a stall.
        assertTrue(metrics.render(source(false, Duration.ofSeconds(61), 0)).contains("bot_stalled{seat=\"player1\"} 0\n"));
        assertTrue(metrics.render(source(false, Duration.ofSeconds(61), 0)).contains("bot_stream_connected{seat=\"player1\"} 0\n"));
    }

    @Test
    void scrapesOverHttpInThePrometheusTextFormat() throws Exception {
        Metrics metrics = new Metrics("player2", ai.brain.journal.Journal.NONE);
        metrics.record(decision(Cluster.BATTLE_CARD_PLACEMENT, "reflex", 5_000_000L));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/metrics", metrics.handler(source(true, Duration.ZERO, 0)));
        server.start();
        try {
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/metrics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("text/plain; version=0.0.4; charset=utf-8", response.headers().firstValue("Content-Type").orElseThrow());
            assertTrue(response.body().startsWith("# HELP bot_decisions_total"));
            assertTrue(response.body().contains("# TYPE bot_decision_seconds histogram\n"));
            assertTrue(response.body().contains("cluster=\"BATTLE_CARD_PLACEMENT\",provider=\"reflex\"} 1\n"));
        } finally {
            server.stop(0);
        }
    }
}
