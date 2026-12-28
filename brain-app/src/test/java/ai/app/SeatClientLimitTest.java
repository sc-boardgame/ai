package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import com.sun.net.httpserver.HttpServer;
import engine.catalog.CatalogFixtures;
import engine.state.PlayerId;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SeatClientLimitTest {

    /** The server limits the requests of a seat; {@code 429} means wait, not give up. */
    @Test
    void aRefusedRequestIsSentAgain() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/view", exchange -> {
            boolean limited = requests.incrementAndGet() < 3;
            exchange.getResponseHeaders().add("Retry-After", "0");
            exchange.sendResponseHeaders(limited ? 429 : 403, -1);
            exchange.close();
        });
        server.start();
        try {
            ReflexBot bot = new ReflexBot(new PlayerId("player1"), CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, 1);
            SeatClient client = new SeatClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "token",
                    bot, record -> { }, Pacing.OFF, Duration.ofMillis(10));
            assertThrows(IllegalStateException.class, client::view);
            assertEquals(3, requests.get());
        } finally {
            server.stop(0);
        }
    }
}
