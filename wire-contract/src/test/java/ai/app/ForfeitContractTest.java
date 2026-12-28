package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.journal.Journal;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.CatalogFixtures;
import engine.query.WinQuery;
import engine.state.PlayerId;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import scboardgame.server.ServerMain;
import scboardgame.server.bootstrap.GameConfig;
import scboardgame.server.bugreport.BugReportConfig;
import scboardgame.server.persistence.PersistenceConfig;

/** An AI that gives up, against the real server: its opponents agree, and they play on without it. */
class ForfeitContractTest {

    private static final PlayerId ONE = new PlayerId("player1");
    private static final PlayerId TWO = new PlayerId("player2");
    private static final PlayerId THREE = new PlayerId("player3");

    private volatile boolean plannedWhenOut;

    @Test
    void theSeatLeavesOnceTheOthersAgreeAndPlansNoMore() throws Exception {
        ServerMain.Running running = ServerMain.start(0, 7, 4096, PersistenceConfig.fromMap(Map.of()), GameConfig.fromMap(Map.of(
                GameConfig.PLAYERS, "player1,player2,player3", GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "7", GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB,player3=tokC")), new BugReportConfig(Optional.empty()));
        URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
        try (SeatClient one = client(base, "tokA", ONE); SeatClient two = client(base, "tokB", TWO); SeatClient three = client(base, "tokC", THREE)) {
            assertFalse(two.askToForfeit(), "the server takes the seat for a person's");
            running.seats().setAi(TWO, true);
            assertTrue(two.askToForfeit());
            assertFalse(two.askToForfeit(), "once a round");
            running.clocks().answerForfeit(ONE, TWO, true);
            running.clocks().answerForfeit(THREE, TWO, true);

            CompletableFuture<SeatClient.Outcome> outcome = new CompletableFuture<>();
            for (SeatClient seat : new SeatClient[] {one, two, three}) {
                seat.bootstrap();
                Thread.ofVirtual().start(() -> {
                    try {
                        SeatClient.Outcome end = seat.run();
                        if (seat == two) {
                            outcome.complete(end);
                        }
                    } catch (Exception e) {
                        outcome.completeExceptionally(e);
                    }
                });
            }
            assertEquals("GAME_OVER", outcome.get(100, TimeUnit.SECONDS).phase());
            assertTrue(running.host().currentState().flow().round() > 1, "the others played on");
            assertTrue(running.host().currentState().forfeited().contains(TWO));
            assertFalse(plannedWhenOut);
        } finally {
            running.stop();
        }
    }

    private SeatClient client(URI base, String token, PlayerId seat) {
        Bot plays = new ReflexBot(seat, CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, 1);
        return new SeatClient(base, token, new Bot() {
            @Override
            public PlayerId seat() {
                return seat;
            }

            @Override
            public Decision decide(SeatInput input, SeatMemory memory) {
                return plays.decide(input, memory);
            }

            @Override
            public void prepare(SeatInput input, SeatMemory memory) {
                plannedWhenOut |= WinQuery.isOut(input.view().state(), seat);
            }
        }, Journal.NONE, Pacing.OFF, Duration.ofMillis(300));
    }
}
