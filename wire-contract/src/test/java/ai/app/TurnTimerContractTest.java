package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.journal.Journal;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.strategist.client.StrategistClient;
import ai.strategist.seat.PlanSeat;
import engine.catalog.CatalogFixtures;
import engine.state.PlayerId;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import scboardgame.server.ServerMain;
import scboardgame.server.bootstrap.GameConfig;
import scboardgame.server.bugreport.BugReportConfig;
import scboardgame.server.clock.ClockConfig;
import scboardgame.server.clock.ClockSnapshot;
import scboardgame.server.host.GameStatus;
import scboardgame.server.persistence.PersistenceConfig;

/** An AI under a short turn timer, against the real server: a strategist who never answers must not cost it a turn. */
class TurnTimerContractTest {

    private static final PlayerId ONE = new PlayerId("player1");
    private static final PlayerId TWO = new PlayerId("player2");

    @Test
    void theSeatStopsWaitingInTimeAndMakesItsOwnMoves() throws Exception {
        ServerMain.Running running = ServerMain.start(0, 7, 4096, PersistenceConfig.fromMap(Map.of()), GameConfig.fromMap(Map.of(
                GameConfig.PLAYERS, "player1,player2", GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "7", GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB",
                ClockConfig.TURN_TIMER, "{\"seconds\":20,\"extensions\":{\"start\":0,\"max\":0,\"everyTurns\":1}}")),
                new BugReportConfig(Optional.empty()));
        URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
        List<Duration> waits = new CopyOnWriteArrayList<>();
        StrategistClient silent = (report, patience) -> {
            waits.add(patience);
            try {
                Thread.sleep(patience);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return StrategistClient.Answer.none("no answer in time");
        };
        PlanSeat planner = new PlanSeat(TWO, CatalogFixtures.m1Stub(), 1, silent, "g", Duration.ofSeconds(60));
        try (SeatClient one = client(base, "tokA", new ReflexBot(ONE, CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, 1));
             SeatClient two = client(base, "tokB", planner)) {
            planner.watchTheClock(two::timeToThink);
            for (SeatClient seat : new SeatClient[] {one, two}) {
                seat.bootstrap();
                Thread.ofVirtual().start(() -> {
                    try {
                        seat.run();
                    } catch (Exception e) {
                        // The assertions below say what is missing.
                    }
                });
            }
            long end = System.nanoTime() + Duration.ofSeconds(120).toNanos();
            while (System.nanoTime() < end && running.host().status().phase() != GameStatus.Phase.EXECUTION) {
                assertTrue(running.clocks().snapshot().seats().stream().noneMatch(ClockSnapshot.Seat::random), "out of time");
                Thread.sleep(50);
            }
            assertEquals(GameStatus.Phase.EXECUTION, running.host().status().phase(), "every order is placed");
            assertEquals(1, planner.history().size());
            assertTrue(!waits.isEmpty() && waits.stream().allMatch(w -> w.compareTo(Duration.ofSeconds(14)) <= 0), waits.toString());
        } finally {
            running.stop();
        }
    }

    private static SeatClient client(URI base, String token, Bot bot) {
        return new SeatClient(base, token, bot, Journal.NONE, Pacing.BRISK, Duration.ofMillis(300));
    }
}
