package ai.app;

import ai.brain.journal.Journal;
import ai.brain.journal.JsonLinesJournal;
import ai.brain.profile.Doctrine;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.DecisionRng;
import ai.playbook.PlaybookOrderPlanner;
import com.sun.net.httpserver.HttpServer;
import engine.catalog.CatalogFixtures;
import engine.state.PlayerId;
import java.io.FileWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * The brain container's entry point (docs/architecture.md §7.2). Environment:
 * <ul>
 *   <li>{@code SC_BASE} — the game server, e.g. {@code http://game-abc:7070}</li>
 *   <li>{@code SC_SEAT} — the seat to play, e.g. {@code player2}</li>
 *   <li>{@code SC_TOKEN} — that seat's bearer token; or {@code SCBG_SEAT_TOKENS} in the server's
 *       own {@code player1=tokA,player2=tokB} form, from which the seat's entry is taken</li>
 *   <li>{@code SC_TIER} — {@code easy} (reflex, hot temperatures) | {@code medium} (default; the tactical bot)
 *       | {@code commander} (tactical with ISMCTS card placement) | {@code hard} (see {@link HardTier})</li>
 *   <li>{@code SC_PROFILE} — {@code random} (default) or {@code DOCTRINE:TEMPERAMENT}</li>
 *   <li>{@code SC_SEED} — the decision seed (default: derived from the seat)</li>
 *   <li>{@code SC_PACING} — {@code off} | {@code brisk} (default) | {@code normal}</li>
 *   <li>{@code SC_JOURNAL} — path of a JSON-lines decision journal (default: none)</li>
 *   <li>{@code SC_HEALTH_PORT} — port of {@code /healthz} and {@code /metrics} (default 8080; {@code 0} disables)</li>
 *   <li>{@code SC_WAIT_FOR_GAME} — seconds to keep retrying a game server that is not answering
 *       yet, because the seat was filled while the game was still being provisioned (default 600;
 *       {@code 0} fails on the first refused connection)</li>
 * </ul>
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> env = System.getenv();
        URI base = URI.create(require(env, "SC_BASE"));
        PlayerId seat = new PlayerId(require(env, "SC_SEAT"));
        String token = tokenFor(env, seat);
        long seed = env.containsKey("SC_SEED") ? Long.parseLong(env.get("SC_SEED")) : seat.leader().hashCode();
        Bot bot = bot(seat, env.getOrDefault("SC_TIER", "medium"), env.getOrDefault("SC_PROFILE", "random"), seed);
        Metrics journal = new Metrics(seat.leader(), env.containsKey("SC_JOURNAL")
                ? new JsonLinesJournal(new FileWriter(env.get("SC_JOURNAL"), StandardCharsets.UTF_8, true))
                : Journal.NONE);
        Pacing pacing = Pacing.named(env.get("SC_PACING"));

        try (SeatClient client = new SeatClient(base, token, bot, journal, pacing, Duration.ofMillis(1500))) {
            HttpServer health = health(Integer.parseInt(env.getOrDefault("SC_HEALTH_PORT", "8080")), client);
            Metrics.expose(health, journal, client);
            System.out.println("ai-brain: seat " + seat.leader() + " on " + base + " tier=" + env.getOrDefault("SC_TIER", "medium"));
            // The seat can be filled before the game server has a ready endpoint, so a refused
            // connection here means "not yet", not "never".
            Startup.awaitGame(client::bootstrap, waitForGame(env), System::nanoTime, Thread::sleep, System.out::println);
            SeatClient.Outcome outcome = client.run();
            System.out.println("ai-brain: " + outcome);
            if (health != null) {
                health.stop(0);
            }
            System.exit(outcome.rejections() == 0 ? 0 : 2);
        }
    }

    static Bot bot(PlayerId seat, String tier, String profileSpec, long seed) {
        PolicyProfile profile;
        if (tier.equalsIgnoreCase("easy")) {
            profile = PolicyProfile.EASY;
        } else if (profileSpec.equalsIgnoreCase("random")) {
            profile = PolicyProfile.random(DecisionRng.of(seed, seat, -1));
        } else {
            String[] parts = profileSpec.split(":");
            profile = new PolicyProfile(Doctrine.valueOf(parts[0].toUpperCase()),
                    parts.length > 1 ? Temperament.valueOf(parts[1].toUpperCase()) : Temperament.BALANCED,
                    PolicyProfile.DEFAULT.temperature());
        }
        if (tier.equalsIgnoreCase("hard")) {
            return HardTier.bot(seat, profile, seed, System.getenv());
        }
        if (tier.equalsIgnoreCase("medium")) {
            return new ai.tactician.TacticalBot(seat, CatalogFixtures.m1Stub(), profile, seed, ai.tactician.TacticalBot.Budget.MEDIUM);
        }
        if (tier.equalsIgnoreCase("commander")) {
            return new ai.tactician.TacticalBot(seat, CatalogFixtures.m1Stub(), profile, seed, ai.tactician.TacticalBot.Budget.COMMANDER);
        }
        return new ReflexBot(seat, CatalogFixtures.m1Stub(), profile, seed, new PlaybookOrderPlanner());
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

    /** {@code GET /healthz}: 200 while the event stream is connected and fresh, 503 otherwise. */
    static HttpServer health(int port, SeatClient client) throws IOException {
        if (port <= 0) {
            return null;
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/healthz", exchange -> {
            boolean ok = client.streamConnected() && client.lastEventAge().compareTo(Duration.ofSeconds(90)) < 0;
            String body = "{\"connected\":" + client.streamConnected() + ",\"lastEventAgeMs\":" + client.lastEventAge().toMillis()
                    + ",\"rejections\":" + client.rejections() + "}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(ok ? 200 : 503, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return server;
    }
}
