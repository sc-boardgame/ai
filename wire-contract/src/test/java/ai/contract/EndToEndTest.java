package ai.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Choice;
import ai.api.Json;
import ai.api.Plan;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.app.Pacing;
import ai.app.SeatClient;
import ai.brain.board.Board;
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
import engine.command.Command;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import scboardgame.server.ServerMain;
import scboardgame.server.bootstrap.GameConfig;
import scboardgame.server.bugreport.BugReportConfig;
import scboardgame.server.clock.ClockConfig;
import scboardgame.server.persistence.PersistenceConfig;

/**
 * docs/implementation-plan.md A1.9: two seat clients play a whole game over HTTP and SSE against
 * the real server, started in process on a free port with injected seat tokens.
 */
class EndToEndTest {

    /** Stopped together at the end: a stopped server's open streams go on failing, loudly, for as long as the JVM runs. */
    private static final List<ServerMain.Running> SERVERS = new CopyOnWriteArrayList<>();

    @AfterAll
    static void stopServers() {
        SERVERS.forEach(ServerMain.Running::stop);
    }

    private static ServerMain.Running start(long seed, Map<String, String> env) {
        ServerMain.Running running = ServerMain.start(0, seed, 64, PersistenceConfig.fromMap(Map.of()),
                GameConfig.fromMap(env), new BugReportConfig(Optional.empty()));
        SERVERS.add(running);
        return running;
    }

    @Test
    void twoBotSeatsPlayAWholeGameOverHttp() throws Exception {
        playAWholeGame("{\"broodWar\":false,\"variants\":[]}");
    }

    @Test
    void twoBotSeatsPlayAScenarioOverHttp() throws Exception {
        playAWholeGame("{\"broodWar\":true,\"variants\":[\"DESPERATE_ALLIANCE\"]}");
    }

    private static void playAWholeGame(String ruleset) throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, ruleset,
                GameConfig.SEED, "4242",
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = start(4242, env);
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
        }
    }

    /** The game's time runs out while the bots play: they stop, whatever they were about to do. */
    @Test
    void aGameWhoseTimeIsUpEndsForTheBots() throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "4242",
                ClockConfig.GAME_ENDS_AT, Instant.now().plusSeconds(4).toString(),
                ClockConfig.TURN_TIMER, TURN_TIMER,
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = start(4242, env);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
            Pacing slow = new Pacing(50, 50, 50);
            SeatClient c1 = new SeatClient(base, "tokA", planSeat("player1"), new InMemoryJournal(), slow, Duration.ofMillis(300));
            SeatClient c2 = new SeatClient(base, "tokB", planSeat("player2"), new InMemoryJournal(), slow, Duration.ofMillis(300));
            c1.bootstrap();
            c2.bootstrap();
            Future<SeatClient.Outcome> f1 = pool.submit(c1::run);
            Future<SeatClient.Outcome> f2 = pool.submit(c2::run);
            assertEquals("GAME_OVER", f1.get(60, java.util.concurrent.TimeUnit.SECONDS).phase());
            assertEquals("GAME_OVER", f2.get(60, java.util.concurrent.TimeUnit.SECONDS).phase());
            c1.close();
            c2.close();
        } finally {
            pool.shutdownNow();
        }
    }

    /** An AI takes over a seat in the middle of a round, with a new token and nothing remembered. */
    @Test
    void anAiTakesOverASeatOfARunningGame() throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "4242",
                ClockConfig.TURN_TIMER, TURN_TIMER,
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = start(4242, env);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
            CountDownLatch enough = new CountDownLatch(40);
            SeatClient leaves = new SeatClient(base, "tokA", planSeat("player1"), record -> enough.countDown(), Pacing.OFF, Duration.ofMillis(300));
            SeatClient stays = new SeatClient(base, "tokB", planSeat("player2"), new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            leaves.bootstrap();
            stays.bootstrap();
            Future<SeatClient.Outcome> left = pool.submit(leaves::run);
            Future<SeatClient.Outcome> stayed = pool.submit(stays::run);
            assertTrue(enough.await(60, java.util.concurrent.TimeUnit.SECONDS));
            leaves.close();
            assertEquals("CLOSED", left.get(60, java.util.concurrent.TimeUnit.SECONDS).phase());

            String token = "a-new-token-for-the-ai-that-takes-over";
            HttpResponse<String> given = HttpClient.newHttpClient().send(HttpRequest.newBuilder(base.resolve("admin/seats/player1/token"))
                    .header("X-Admin-Token", running.adminToken()).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"token\":\"" + token + "\",\"ai\":true}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, given.statusCode(), given.body());
            SeatClient takesOver = new SeatClient(base, token, planSeat("player1"), new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            takesOver.bootstrap();
            SeatClient.Outcome outcome = pool.submit(takesOver::run).get(180, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("GAME_OVER", outcome.phase());
            assertEquals(0, outcome.rejections());
            assertTrue(outcome.commands() > 50, "commands " + outcome.commands());
            assertEquals("GAME_OVER", stayed.get(60, java.util.concurrent.TimeUnit.SECONDS).phase());
            takesOver.close();
            stays.close();
        } finally {
            pool.shutdownNow();
        }
    }

    /** The server isn't told that an AI holds the first seat: the AI lets the person go first by itself. */
    @Test
    void anAiChoosesItsFactionLast() throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[\"AI_FACTIONS_LAST\"]}",
                GameConfig.SEED, "4242",
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = start(4242, env);
        boolean firstIsOne = !running.host().legalCommands(new PlayerId("player1")).isEmpty();
        String ai = firstIsOne ? "player1" : "player2";
        PlayerId person = new PlayerId(firstIsOne ? "player2" : "player1");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
        try (SeatClient client = client(base, firstIsOne ? "tokA" : "tokB", ai, new InMemoryJournal(), 11)) {
            client.bootstrap();
            pool.submit(client::run);
            await(() -> !running.host().legalCommands(person).isEmpty());
            assertTrue(running.host().currentState().players().isEmpty(), "nobody has a faction yet");

            running.host().submit(person, running.host().legalCommands(person).getFirst());
            await(() -> running.host().currentState().players().size() == 2);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 200 && !condition.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertTrue(condition.getAsBoolean());
    }

    private static final String TURN_TIMER = "{\"seconds\":180,\"extensions\":{\"start\":3,\"max\":5,\"everyTurns\":3}}";

    private static PlanSeat planSeat(String id) {
        return new PlanSeat(new PlayerId(id), CatalogFixtures.m1Stub(), 1, StrategistClient.NONE, id, Duration.ofSeconds(45));
    }

    private static SeatClient client(URI base, String token, String seat, InMemoryJournal journal, long seed) {
        PlayerId id = new PlayerId(seat);
        ReflexBot bot = new ReflexBot(id, CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, seed, new PlaybookOrderPlanner());
        return new SeatClient(base, token, bot, journal, Pacing.OFF, Duration.ofMillis(300));
    }

    /** Stays with the plan at hand and takes the first option: what matters here is when he is asked. */
    private static final class Steady implements StrategistClient {
        private final List<SituationReport> asked = new CopyOnWriteArrayList<>();

        @Override
        public Answer ask(SituationReport r, Duration patience) {
            asked.add(r);
            RoundPlan plan = !r.candidates().isEmpty() ? Json.read(r.candidates().get(0).command(), RoundPlan.class)
                    : r.lastPlan().map(Plan::plan).orElse(RoundPlan.empty());
            return Answer.of(new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), plan, new Choice("", List.of(1)), Usage.NONE, ""));
        }

        private long asked(CallKind kind, String phase) {
            return asked.stream().filter(r -> r.callKind() == kind && r.phase().startsWith(phase)).count();
        }
    }

    /**
     * The AI seat is told that a round begins while the other seat still has the first placement,
     * and thinks again at every order it places and every order it executes.
     */
    @Test
    void aSeatThinksAtEveryOrderAndWhileAnotherPlacesFirst() throws Exception {
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, "91010",
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = start(91010, env);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
            Steady s1 = new Steady();
            Planner p1 = new Planner("player1", s1);
            Planner p2 = new Planner("player2", StrategistClient.NONE);
            SeatClient c1 = new SeatClient(base, "tokA", p1, new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            SeatClient c2 = new SeatClient(base, "tokB", p2, new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            c1.bootstrap();
            c2.bootstrap();
            Future<SeatClient.Outcome> f1 = pool.submit(c1::run);
            Future<SeatClient.Outcome> f2 = pool.submit(c2::run);
            assertEquals(0, f1.get(300, java.util.concurrent.TimeUnit.SECONDS).rejections());
            assertEquals(0, f2.get(300, java.util.concurrent.TimeUnit.SECONDS).rejections());
            assertTrue(p1.early.get() > 0 && p2.early.get() > 0, "planned early: " + p1.early + " and " + p2.early);
            assertEquals(p1.placed.get() - s1.asked(CallKind.DEEP, "Planning"), s1.asked(CallKind.REVISE, "Planning"), "at every order placed");
            assertEquals(p1.revealed.get(), s1.asked(CallKind.REVISE, "Execution"), "at every order executed");
            assertTrue(s1.asked(CallKind.CHOICE, "Battle") > 0 && s1.asked(CallKind.CHOICE, "Setup") > 0, "in battles and the setup");
            assertEquals(List.of(), p1.lapses);
            assertEquals(List.of(), p2.lapses);
            c1.close();
            c2.close();
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * The opening of a game a player lost interest in: the AI's Mobilize and Build on Hydrax both
     * went for an Event card, because the seat had lost track of its orders. Two units and a base
     * belong where it sends them; since it plays for points that is Halcyon's conquest area, before
     * the person founds his own there.
     */
    @Test
    void theOpeningOfALoggedGameIsPlayedAsPlanned() throws Exception {
        PlayerId ai = new PlayerId("player2");
        Map<String, String> env = Map.of(
                GameConfig.PLAYERS, "player1,player2",
                GameConfig.RULESET, "{\"broodWar\":true,\"variants\":[]}",
                GameConfig.SEED, Long.toString(LoggedOpening.SEED),
                GameConfig.SEAT_TOKENS, "player1=tokA,player2=tokB");
        ServerMain.Running running = start(LoggedOpening.SEED, env);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            URI base = URI.create("http://127.0.0.1:" + running.port() + "/");
            Planner person = new Planner("player1", StrategistClient.NONE);
            Planner planner = new Planner("player2", StrategistClient.NONE);
            LoggedOpening scripted = LoggedOpening.person(person);
            LoggedOpening setup = LoggedOpening.ai(planner);
            SeatClient c1 = new SeatClient(base, "tokA", scripted, new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            SeatClient c2 = new SeatClient(base, "tokB", setup, new InMemoryJournal(), Pacing.OFF, Duration.ofMillis(300));
            c1.bootstrap();
            c2.bootstrap();
            Future<SeatClient.Outcome> f1 = pool.submit(c1::run);
            Future<SeatClient.Outcome> f2 = pool.submit(c2::run);
            SeatInput second = planner.secondRound.get(180, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0, setup.left(), "the logged setup was played");
            assertTrue(scripted.left() <= 1, "of the logged moves only his base on Halcyon may have become impossible");
            Board board = new Board(second.view(), CatalogFixtures.m1Stub());
            PlanetId halcyon = new PlanetId("halcyon");
            assertTrue(board.basesOf(ai).stream().anyMatch(b -> b.planet().equals(halcyon) && b.areaIndex() == 0), "a base in Halcyon's conquest area");
            assertTrue(board.unitsOf(ai, halcyon).size() >= 2, "both units on Halcyon");
            assertEquals(List.of(), planner.wasted, "orders given up for an Event card");
            assertEquals(List.of(), planner.lapses);
            c1.close();
            c2.close();
            f1.get(60, java.util.concurrent.TimeUnit.SECONDS);
            f2.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    /** The AI seat, watched: how often it plans before its turn, and whether it knows the round and its own orders. */
    private static final class Planner implements Bot {
        private final PlanSeat seat;
        private final AtomicInteger early = new AtomicInteger();
        private final List<String> lapses = new CopyOnWriteArrayList<>();
        private final List<Command> wasted = new CopyOnWriteArrayList<>();
        private final CompletableFuture<SeatInput> secondRound = new CompletableFuture<>();

        private final AtomicInteger placed = new AtomicInteger();
        private final AtomicInteger revealed = new AtomicInteger();

        private Planner(String id, StrategistClient client) {
            seat = new PlanSeat(new PlayerId(id), CatalogFixtures.m1Stub(), 1, client, id, Duration.ofSeconds(45));
        }

        @Override
        public PlayerId seat() {
            return seat.seat();
        }

        @Override
        public Decision decide(SeatInput input, SeatMemory memory) {
            check(input, memory);
            Decision decision = seat.decide(input, memory);
            if (decision.command() instanceof Command.PlaceOrder) {
                placed.incrementAndGet();
            } else if (decision.command() instanceof Command.RevealOrder) {
                revealed.incrementAndGet();
            }
            if (memory.round() == 1 && decision.command() instanceof Command.TakeEventCardOption) {
                wasted.add(decision.command());
            }
            return decision;
        }

        private void check(SeatInput input, SeatMemory memory) {
            input.view().state().orderStacks().forEach((planet, stack) -> {
                long there = stack.stream().filter(o -> o.owner().equals(seat())).count();
                if (there != memory.ownOrdersOn(planet).size()) {
                    lapses.add("round " + memory.round() + ": " + there + " orders on " + planet.name() + ", remembers " + memory.ownOrdersOn(planet));
                }
            });
            if (memory.round() == 2) {
                secondRound.complete(input);
            }
        }

        @Override
        public void prepare(SeatInput input, SeatMemory memory) {
            check(input, memory);
            early.incrementAndGet();
            seat.prepare(input, memory);
        }
    }
}
