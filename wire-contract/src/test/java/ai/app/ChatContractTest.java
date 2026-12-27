package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.app.TableChat.ChatMessage;
import ai.brain.journal.Journal;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import engine.catalog.CatalogFixtures;
import engine.state.PlayerId;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import scboardgame.server.ServerMain;
import scboardgame.server.bootstrap.GameConfig;
import scboardgame.server.bugreport.BugReportConfig;
import scboardgame.server.persistence.PersistenceConfig;

/** The seat client's side of the in-game chat against the real server. */
class ChatContractTest {

    @Test
    void twoSeatsHearEachOther() throws Exception {
        ServerMain.Running running = ServerMain.start(0, 7, 64, PersistenceConfig.fromMap(Map.of()), GameConfig.fromMap(Map.of(
                GameConfig.PLAYERS, "player1,player2", GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "7", GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB")), new BugReportConfig(Optional.empty()));
        URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
        try (SeatClient one = client(base, "tokA", "player1"); SeatClient two = client(base, "tokB", "player2")) {
            LinkedBlockingQueue<Object> heard = new LinkedBlockingQueue<>();
            two.audience(new Audience() {
                @Override
                public void onConnected() {
                    heard.add("connected");
                }

                @Override
                public void onChat(ChatMessage message) {
                    heard.add(message);
                }
            });
            two.bootstrap();
            assertEquals("connected", heard.poll(10, TimeUnit.SECONDS));
            one.say("GL \"HF\" ✌");
            ChatMessage message = (ChatMessage) heard.poll(10, TimeUnit.SECONDS);
            assertEquals("GL \"HF\" ✌", message.text());
            assertEquals("player1", message.from());
            assertEquals(true, message.ai());
            assertEquals(Optional.of(List.of(message)), two.chatAfter(0));
            assertEquals(Optional.of(List.of()), two.chatAfter(message.id()));
        } finally {
            running.stop();
        }
    }

    private static SeatClient client(URI base, String token, String seat) {
        PlayerId id = new PlayerId(seat);
        return new SeatClient(base, token, new ReflexBot(id, CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, 1), Journal.NONE, Pacing.OFF, Duration.ofMillis(300));
    }
}
