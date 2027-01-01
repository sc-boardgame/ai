package ai.app;

import ai.api.CallKind;
import ai.api.Json;
import ai.api.Notebook;
import ai.brain.journal.Journal;
import ai.brain.journal.JsonLinesJournal;
import ai.sim.DeskGame;
import ai.strategist.client.HttpStrategistClient;
import ai.strategist.client.StrategistClient;
import ai.strategist.seat.Notes;
import ai.strategist.seat.PlanSeat;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import engine.catalog.CatalogFixtures;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.io.FileWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The brain container's entry point (docs/architecture.md §7.2). Environment:
 * <ul>
 *   <li>{@code SC_BASE} — the game server, e.g. {@code http://game-abc:7070}</li>
 *   <li>{@code SC_SEAT} — the seat to play, e.g. {@code player2}</li>
 *   <li>{@code SC_TOKEN} — that seat's bearer token; or {@code SCBG_SEAT_TOKENS} in the server's
 *       own {@code player1=tokA,player2=tokB} form, from which the seat's entry is taken</li>
 *   <li>{@code SC_STRATEGIST_URL} — the strategist sidecar that thinks for the seat (default: none)</li>
 *   <li>{@code SC_PLAN_DESK} — a directory where someone answers the planning requests by hand
 *       instead of a strategist ({@link DeskGame}); for playing against people without an API key</li>
 *   <li>{@code SC_PLAN_WAIT} — seconds one decision may take: the round's plan, an order (default 60)</li>
 *   <li>{@code SC_GAME_ID} — the key recordings and metering use (default: the seat)</li>
 *   <li>{@code SC_SEED} — the decision seed (default: derived from the seat)</li>
 *   <li>{@code SC_PACING} — {@code off} | {@code brisk} (default) | {@code normal}</li>
 *   <li>{@code SC_JOURNAL} — path of a JSON-lines decision journal (default: none)</li>
 *   <li>{@code SC_NOTES} — a file with what the seat has written down for the notebook, which then survives a restart (default: kept in memory)</li>
 *   <li>{@code SC_HEALTH_PORT} — port of {@code /healthz}, {@code /metrics}, {@code /notes}, {@code /usage} and {@code /review} (default 8080; {@code 0} disables). With it the
 *       brain stays up after the game to hand over its notes ({@link Review}); without it, it exits</li>
 *   <li>{@code SC_WAIT_FOR_GAME} — seconds to keep retrying a game server that is not answering
 *       yet, because the seat was filled while the game was still being provisioned (default 600;
 *       {@code 0} fails on the first refused connection)</li>
 * </ul>
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        try {
            play(System.getenv());
        } catch (Throwable e) {
            System.getLogger("ai-brain").log(System.Logger.Level.ERROR, "the brain failed", e);
            System.exit(1); // the health server would keep the process up, and nobody would restart it
        }
    }

    private static void play(Map<String, String> env) throws Exception {
        URI base = URI.create(require(env, "SC_BASE"));
        PlayerId seat = new PlayerId(require(env, "SC_SEAT"));
        String token = tokenFor(env, seat);
        long seed = env.containsKey("SC_SEED") ? Long.parseLong(env.get("SC_SEED")) : seat.leader().hashCode();
        AtomicReference<Thinking> planned = new AtomicReference<>();
        AtomicReference<Consumer<PlanSeat.Thought>> thoughts = new AtomicReference<>(t -> { });
        StrategistClient strategist = strategist(env);
        PlanSeat bot = bot(seat, seed, env, strategist, planned, t -> thoughts.get().accept(t));
        Review review = new Review(() -> bot.notes().all());
        Metrics journal = new Metrics(seat.leader(), env.containsKey("SC_JOURNAL")
                ? new JsonLinesJournal(new FileWriter(env.get("SC_JOURNAL"), StandardCharsets.UTF_8, true))
                : Journal.NONE);
        Pacing pacing = Pacing.named(env.get("SC_PACING"));

        try (SeatClient client = new SeatClient(base, token, bot, journal, pacing, Duration.ofMillis(1500))) {
            HttpServer health = health(Integer.parseInt(env.getOrDefault("SC_HEALTH_PORT", "8080")), client, planned::get, review, () -> bot.notes().log(), strategist::tokensUsed);
            Metrics.expose(health, journal, client);
            System.out.println("ai-brain: seat " + seat.leader() + " on " + base + " strategist=" + env.getOrDefault("SC_STRATEGIST_URL", "none"));
            TableChat chat = new TableChat(seat, CatalogFixtures.m1Stub(), client, strategist, planner(bot), gameId(env, seat), System::nanoTime);
            bot.watchTheClock(client::timeToThink);
            if (strategist != StrategistClient.NONE) {
                client.audience(chat);
                bot.mayGiveUp(() -> giveUp(client));
                thoughts.set(t -> {
                    if (t.kind() == CallKind.DEEP) {
                        chat.roundWentWrong(bot.slips());
                    }
                });
                Thread.ofVirtual().name("chat").start(chat);
            }
            // The seat can be filled before the game server has a ready endpoint, so a refused
            // connection here means "not yet", not "never".
            Startup.awaitGame(client::bootstrap, waitForGame(env), System::nanoTime, Thread::sleep, System.out::println);
            SeatClient.Outcome outcome = client.run();
            System.out.println("ai-brain: " + outcome);
            if (health == null) {
                System.exit(outcome.rejections() == 0 ? 0 : 2);
            }
            // Whoever runs this seat may still ask what it wrote down, and takes it down when he is done.
            // Until then it stays in the chat.
            review.gameOver();
            Thread.currentThread().join();
        }
    }

    /**
     * The strategist is asked over HTTP; a seat without one (no {@code SC_STRATEGIST_URL}) plays
     * every round from the best plan written by rule, and stays silent in the chat.
     */
    private static StrategistClient strategist(Map<String, String> env) {
        String url = env.get("SC_STRATEGIST_URL");
        return env.containsKey("SC_PLAN_DESK") ? DeskGame.strategist(Path.of(env.get("SC_PLAN_DESK")), CatalogFixtures.m1Stub(), Notebook.EMPTY)
                : url == null || url.isBlank() ? StrategistClient.NONE : new HttpStrategistClient(URI.create(url));
    }

    private static String gameId(Map<String, String> env, PlayerId seat) {
        return env.getOrDefault("SC_GAME_ID", seat.leader());
    }

    static PlanSeat bot(PlayerId seat, long seed, Map<String, String> env, StrategistClient strategist, AtomicReference<Thinking> planned,
                        Consumer<PlanSeat.Thought> thoughts) {
        String patience = env.get("SC_PLAN_WAIT");
        return new PlanSeat(seat, CatalogFixtures.m1Stub(), seed, strategist, gameId(env, seat),
                Duration.ofSeconds(patience == null || patience.isBlank() ? 60L : Long.parseLong(patience.trim())),
                t -> {
                    thoughts.accept(t);
                    planned.updateAndGet(before -> Thinking.after(before, t));
                    System.out.printf(Locale.ROOT, "round %d, %s: %s%s%.1f s: %s%n", t.round(), t.about(), t.answered() ? "answered" : "no answer",
                            t.why().isEmpty() ? ", " : " (" + t.why() + "), ", t.waited().toMillis() / 1000.0, t.result());
                }, notes(env));
    }

    private static Notes notes(Map<String, String> env) {
        String file = env.get("SC_NOTES");
        return file == null || file.isBlank() ? Notes.inMemory() : Notes.at(Path.of(file));
    }

    /** How long a game server that is still starting is given to answer. */
    static Duration waitForGame(Map<String, String> env) {
        String seconds = env.get("SC_WAIT_FOR_GAME");
        return Duration.ofSeconds(seconds == null || seconds.isBlank() ? 600L : Long.parseLong(seconds.trim()));
    }

    static String tokenFor(Map<String, String> env, PlayerId seat) {
        if (env.containsKey("SC_TOKEN")) {
            return env.get("SC_TOKEN");
        }
        String all = require(env, "SCBG_SEAT_TOKENS");
        for (String entry : all.split(",")) {
            int eq = entry.indexOf('=');
            if (eq > 0 && entry.substring(0, eq).trim().equals(seat.leader())) {
                return entry.substring(eq + 1).trim();
            }
        }
        throw new IllegalArgumentException("no token for " + seat.leader() + " in SCBG_SEAT_TOKENS");
    }

    private static String require(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing environment variable " + key);
        }
        return value;
    }

    /**
     * How the strategist did in the round so far: whether its last answer came, else why not; the
     * longest it took; how often it answered; whether the seat has to do without it for now.
     */
    record Thinking(int round, boolean answered, String why, Duration longest, int thoughts, boolean absent) {

        static Thinking after(Thinking before, PlanSeat.Thought t) {
            boolean same = before != null && before.round() == t.round();
            Duration longest = same && before.longest().compareTo(t.waited()) > 0 ? before.longest() : t.waited();
            return new Thinking(t.round(), t.answered(), t.answered() ? "" : openly(t.why()), longest, (same ? before.thoughts() : 0) + (t.answered() ? 1 : 0),
                    t.absent());
        }

        /** The host reads this and plays too: what is wrong with a plan would tell him what is in it. The log has it all. */
        private static String openly(String why) {
            return why.replaceFirst("(?s)^(its (?:new )?plan does not work|malformed plan): .*", "$1");
        }
    }

    /** For whoever wants to show it: null before the first decision. {@code claude} says that the strategist answered, whoever it is. */
    static String planner(Thinking t) {
        return t == null ? "null" : "{\"round\":" + t.round() + ",\"claude\":" + t.answered() + ",\"why\":" + Json.write(t.why())
                + ",\"seconds\":" + t.longest().toSeconds() + ",\"thoughts\":" + t.thoughts() + ",\"absent\":" + t.absent() + "}";
    }

    /** {@code GET /healthz}: 200 while the event stream is connected and fresh and once the game is over, 503 otherwise. */
    static HttpServer health(int port, SeatClient client, Supplier<Thinking> planned, Review review, Supplier<Notes.Log> notes,
                             Supplier<OptionalLong> tokens) throws IOException {
        if (port <= 0) {
            return null;
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/healthz", exchange -> {
            boolean ok = review.isGameOver() || client.streamConnected() && client.lastEventAge().compareTo(Duration.ofSeconds(90)) < 0;
            String body = "{\"connected\":" + client.streamConnected() + ",\"lastEventAgeMs\":" + client.lastEventAge().toMillis()
                    + ",\"rejections\":" + client.rejections()
                    + ",\"planner\":" + planner(planned.get()) + "}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(ok ? 200 : 503, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.createContext("/review", review);
        server.createContext("/notes", json(notes::get));
        server.createContext("/usage", json(() -> {
            OptionalLong used = tokens.get();
            return Collections.singletonMap("tokens", used.isPresent() ? used.getAsLong() : null);
        }));
        server.start();
        return server;
    }

    /**
     * For the manager only, never for a player. {@code GET /notes}: what the seat has written for the notebook so far.
     * {@code GET /usage}: {@code {"tokens":1234}}, what it has used of its cap, or {@code null} if nobody can say.
     */
    static HttpHandler json(Supplier<Object> answer) {
        return exchange -> {
            byte[] out = Json.write(answer.get()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (var body = exchange.getResponseBody()) {
                body.write(out);
            }
        };
    }

    /** The offer, with a word in the chat: always the same one, because the planner's own could tell what it holds. */
    private static void giveUp(SeatClient client) {
        try {
            if (client.askToForfeit()) {
                client.say(TableChat.GIVING_UP);
            }
        } catch (IOException e) {
            System.err.println("giving up: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The chat's line to the planning. */
    private static TableChat.Planner planner(PlanSeat bot) {
        return new TableChat.Planner() {
            @Override
            public void heard(String hint) {
                bot.heard(hint);
            }

            @Override
            public String reason(OrderType type, PlanetId planet) {
                return bot.reason(type, planet);
            }

            @Override
            public String reasonToDefend(PlanetId planet) {
                return bot.reasonToDefend(planet);
            }
        };
    }
}
