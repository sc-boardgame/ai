package ai.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.app.Pacing;
import ai.app.SeatClient;
import ai.brain.journal.InMemoryJournal;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlaybookOrderPlanner;
import ai.strategist.client.StrategistClient;
import ai.strategist.seat.PlanSeat;
import engine.catalog.CatalogFixtures;
import engine.state.PlayerId;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import scboardgame.server.ServerMain;
import scboardgame.server.bootstrap.GameConfig;
import scboardgame.server.bugreport.BugReportConfig;
import scboardgame.server.persistence.PersistenceConfig;

/**
 * docs/implementation-plan.md A1.9: two seat clients play a whole game over HTTP and SSE against
 * the real server, started in process on a free port with injected seat tokens.
 */
class EndToEndTest {

    @Test
    void twoBotSeatsPlayAWholeGameOverHttp() throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":false,\"variants\":[]}",
                GameConfig.SEED, "4242",
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = ServerMain.start(0, 4242, 64, PersistenceConfig.fromMap(Map.of()),
                GameConfig.fromMap(env), new BugReportConfig(Optional.empty()));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
            InMemoryJournal j1 = new InMemoryJournal();
            InMemoryJournal j2 = new InMemoryJournal();
            SeatClient c1 = client(base, "tokA", "player1", j1, 11);
            SeatClient c2 = client(base, "tokB", "player2", j2, 12);
            c1.bootstrap();
            c2.bootstrap();
            Future<SeatClient.Outcome> f1 = pool.submit(c1::run);
            Future<SeatClient.Outcome> f2 = pool.submit(c2::run);
            SeatClient.Outcome o1 = f1.get(180, java.util.concurrent.TimeUnit.SECONDS);
            SeatClient.Outcome o2 = f2.get(180, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("GAME_OVER", o1.phase());
            assertEquals("GAME_OVER", o2.phase());
            assertEquals(0, o1.rejections() + o2.rejections());
            assertTrue(o1.commands() + o2.commands() > 50, "commands " + o1.commands() + " + " + o2.commands());
            assertEquals(o1.commands(), j1.records().size());
            assertTrue(j1.records().stream().anyMatch(r -> r.playInstance().isPresent()));
            c1.close();
            c2.close();
        } finally {
            pool.shutdownNow();
            running.stop();
        }
    }

    private static SeatClient client(URI base, String token, String seat, InMemoryJournal journal, long seed) {
        PlayerId id = new PlayerId(seat);
        ReflexBot bot = new ReflexBot(id, CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, seed, new PlaybookOrderPlanner());
        return new SeatClient(base, token, bot, journal, Pacing.OFF, Duration.ofMillis(300));
    }

    /** The AI seat is told that a round begins while the other seat still has the first placement. */
    @Test
    void aSeatPlansWhileAnotherPlacesFirst() throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "91010",
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = ServerMain.start(0, 91010, 64, PersistenceConfig.fromMap(Map.of()),
                GameConfig.fromMap(env), new BugReportConfig(Optional.empty()));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
            Planner p1 = new Planner("player1");
            Planner p2 = new Planner("player2");
            SeatClient c1 = new SeatClient(base, "tokA", p1, new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            SeatClient c2 = new SeatClient(base, "tokB", p2, new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            c1.bootstrap();
            c2.bootstrap();
            Future<SeatClient.Outcome> f1 = pool.submit(c1::run);
            Future<SeatClient.Outcome> f2 = pool.submit(c2::run);
            assertEquals(0, f1.get(300, java.util.concurrent.TimeUnit.SECONDS).rejections());
            assertEquals(0, f2.get(300, java.util.concurrent.TimeUnit.SECONDS).rejections());
            assertTrue(p1.early.get() > 0 && p2.early.get() > 0, "planned early: " + p1.early + " and " + p2.early);
            c1.close();
            c2.close();
        } finally {
            pool.shutdownNow();
            running.stop();
        }
    }

    /** The AI seat, counting the rounds it was asked to plan before its turn. */
    private static final class Planner implements Bot {
        private final PlanSeat seat;
        private final AtomicInteger early = new AtomicInteger();

        private Planner(String id) {
            seat = new PlanSeat(new PlayerId(id), CatalogFixtures.m1Stub(), 1, StrategistClient.NONE, id, Duration.ofSeconds(45));
        }

        @Override
        public PlayerId seat() {
            return seat.seat();
        }

        @Override
        public Decision decide(SeatInput input, SeatMemory memory) {
            return seat.decide(input, memory);
        }

        @Override
        public void prepare(SeatInput input, SeatMemory memory) {
            early.incrementAndGet();
            seat.prepare(input, memory);
        }
    }
}
