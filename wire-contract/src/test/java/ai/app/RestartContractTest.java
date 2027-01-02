package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.journal.Journal;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.CommandKinds;
import ai.brain.reflex.ReflexBot;
import engine.catalog.CatalogFixtures;
import engine.state.GameState;
import engine.state.PlayerId;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import scboardgame.server.ServerMain;
import scboardgame.server.bootstrap.GameConfig;
import scboardgame.server.bugreport.BugReportConfig;
import scboardgame.server.persistence.PersistenceConfig;

/** Two AIs play a whole game at the real server while the line to it breaks, as it does when the server restarts. */
class RestartContractTest {

    private static final int UNBROKEN = Integer.MAX_VALUE;

    @Test
    void theSeatsPlayOnWhenTheServerIsBack() throws Exception {
        assertEquals(playedWith(UNBROKEN, false), playedWith(150, false));
    }

    /** The server carried the command out, but its answer was lost: the seat remembers the command all the same. */
    @Test
    void aCommandWithoutAnAnswerIsRemembered() throws Exception {
        assertEquals(playedWith(UNBROKEN, false), playedWith(60, true));
    }

    /** The final state of a game in which the line breaks at every {@code nth} command. */
    private static GameState playedWith(int nth, boolean delivered) throws Exception {
        ServerMain.Running running = ServerMain.start(0, 7, 4096, PersistenceConfig.fromMap(Map.of()), GameConfig.fromMap(Map.of(
                GameConfig.PLAYERS, "player1,player2", GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "7", GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB")), new BugReportConfig(Optional.empty()));
        try (Line line = new Line(running, nth, delivered);
             SeatClient one = client(line, "tokA", "player1"); SeatClient two = client(line, "tokB", "player2")) {
            List<CompletableFuture<SeatClient.Outcome>> outcomes = List.of(played(one), played(two));
            for (CompletableFuture<SeatClient.Outcome> outcome : outcomes) {
                assertEquals("GAME_OVER", outcome.get(100, TimeUnit.SECONDS).phase());
                assertEquals(0, outcome.get().rejections());
            }
            assertTrue(nth == UNBROKEN || line.breaks.get() > 1, "the line broke " + line.breaks + " times");
            return running.host().currentState();
        } finally {
            running.stop();
        }
    }

    private static SeatClient client(Line line, String token, String seat) {
        return new SeatClient(URI.create("http://127.0.0.1:" + line.port + "/"), token,
                new ReflexBot(new PlayerId(seat), CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, 1), Journal.NONE, Pacing.OFF, Duration.ofMillis(100));
    }

    private static CompletableFuture<SeatClient.Outcome> played(SeatClient seat) throws Exception {
        seat.bootstrap();
        CompletableFuture<SeatClient.Outcome> outcome = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                outcome.complete(seat.run());
            } catch (Exception e) {
                outcome.completeExceptionally(e);
            }
        });
        return outcome;
    }

    /**
     * Passes everything on to the server, until it breaks: every connection is cut, and for a while none is accepted.
     * Where both seats may act, player2 hears of it after player1 is done: who is quicker would change the game.
     */
    private static final class Line implements AutoCloseable {

        final int port;
        final AtomicInteger breaks = new AtomicInteger();
        private final ServerMain.Running server;
        private final int nth;
        private final boolean delivered;
        private final AtomicInteger posts = new AtomicInteger();
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();
        private volatile ServerSocket door;

        Line(ServerMain.Running server, int nth, boolean delivered) throws IOException {
            this.server = server;
            this.nth = nth;
            this.delivered = delivered;
            open(0);
            this.port = door.getLocalPort();
        }

        private void open(int at) throws IOException {
            ServerSocket opened = new ServerSocket();
            opened.setReuseAddress(true);
            opened.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), at));
            door = opened;
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Socket client = opened.accept();
                        Socket there = new Socket(InetAddress.getLoopbackAddress(), server.port());
                        sockets.addAll(List.of(client, there));
                        Thread.ofVirtual().start(() -> pass(client, there, true));
                        Thread.ofVirtual().start(() -> pass(there, client, false));
                    }
                } catch (IOException e) {
                    // the door was closed
                }
            });
        }

        private void pass(Socket from, Socket to, boolean request) {
            byte[] buffer = new byte[65536];
            try (from; to) {
                for (int n; (n = from.getInputStream().read(buffer)) > 0; ) {
                    String text = request ? new String(buffer, 0, n, StandardCharsets.ISO_8859_1) : "";
                    while (text.startsWith("GET /api/legal-commands") && text.contains("Bearer tokB") && mayAct(new PlayerId("player1"))) {
                        Thread.sleep(1);
                    }
                    boolean breaks = text.startsWith("POST /api/commands")
                            && posts.incrementAndGet() % nth == 0;
                    if (!breaks) {
                        to.getOutputStream().write(buffer, 0, n);
                    } else if (delivered) {
                        from.shutdownOutput(); // no answer gets through
                        to.getOutputStream().write(buffer, 0, n);
                        while (from.getInputStream().available() > 0) {
                            to.getOutputStream().write(buffer, 0, from.getInputStream().read(buffer));
                        }
                        Thread.sleep(200);
                        breakDown();
                    } else {
                        breakDown();
                    }
                }
            } catch (IOException | InterruptedException e) {
                // cut
            }
        }

        private boolean mayAct(PlayerId seat) {
            return !CommandKinds.waits(CommandKinds.choices(server.host().legalCommands(seat)));
        }

        private void breakDown() throws IOException, InterruptedException {
            breaks.incrementAndGet();
            door.close();
            for (Socket socket : sockets) {
                socket.close();
            }
            sockets.clear();
            Thread.sleep(400);
            open(port);
        }

        @Override
        public void close() throws IOException {
            door.close();
        }
    }
}
