package ai.app;

import ai.brain.journal.DecisionRecord;
import ai.brain.journal.Journal;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.CommandKinds;
import ai.brain.seat.Bot;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.brain.wire.WireCodec;
import ai.tactician.TacticalBot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import engine.catalog.CatalogFixtures;
import engine.command.Command;
import engine.command.Rejection;
import engine.query.ScenarioQuery;
import engine.query.SetupQuery;
import engine.query.VariantQuery;
import engine.query.WinQuery;
import engine.state.Frame;
import engine.state.PlayerId;
import engine.view.PlayerView;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

/**
 * The seat client (docs/architecture.md §5.2): the only part that speaks to the server, and
 * deliberately dumb. Bootstraps from {@code /api/view}, listens on {@code /api/events} with
 * {@code Last-Event-ID}, and on every wake-up re-reads {@code /api/legal-commands}; when the list
 * is non-empty it re-reads the view, asks the bot, paces, and {@code POST}s the chosen command.
 * Redacted events (from the stream and from the command response, de-duplicated by {@code seq})
 * feed the seat's memory. A {@code 422} is a bot bug: journaled, counted, and answered with the
 * first offered command so the game keeps moving.
 */
public final class SeatClient implements TableChat.Table, AutoCloseable {

    /** How long the stream may trail behind a view before what it owes is given up. */
    private static final Duration STREAM_LAG = Duration.ofSeconds(15);
    private static final long RECONNECT_MS = 250;
    /** The server may be gone for good after the game, and the brain stays up. */
    private static final long LONGEST_RECONNECT_MS = 4_000;

    /** The server is up and answers something nobody expects: asking again would not help. */
    private static final class UnexpectedAnswer extends IOException {
        private static final long serialVersionUID = 1L;

        UnexpectedAnswer(String message) {
            super(message);
        }
    }

    /** A command whose answer never came, and where the memory stood when it was sent. */
    private record Unanswered(UnaryOperator<SeatMemory> remember, long seq) {
    }

    /** How a run ended. */
    public record Outcome(String phase, int commands, int rejections, long lastSeq) {
    }

    private final URI base;
    private final String token;
    private final Bot bot;
    private final PlayerId seat;
    /** Plays the Overmind nobody plays in Trump Card, from the rules alone: his turns are short and many. */
    private final Bot overmind;
    private final Journal journal;
    private final Pacing pacing;
    private final Duration pollInterval;
    private final HttpClient http;
    private final LinkedBlockingQueue<WireCodec.EventEnvelope> events = new LinkedBlockingQueue<>();
    private final AtomicLong lastEventSeq = new AtomicLong(-1);
    private final AtomicLong lastEventAtNanos = new AtomicLong(System.nanoTime());
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final TurnClock clock;
    private volatile Audience audience = Audience.NONE;
    private volatile boolean streamConnected;
    private Thread streamThread;
    private SeatMemory memory;
    private long appliedSeq = -1;
    /** Events that arrived before one that comes ahead of them. */
    private final TreeMap<Long, WireCodec.EventEnvelope> early = new TreeMap<>();
    private int preparedRound;
    private int commands;
    private int rejections;
    private int consecutiveRejections;
    private Unanswered unanswered;
    /** The wait before the next attempt while the server is away; 0 while it answers. */
    private long away;

    public SeatClient(URI base, String token, Bot bot, Journal journal, Pacing pacing, Duration pollInterval) {
        this.base = base.toString().endsWith("/") ? base : URI.create(base + "/");
        this.token = token;
        this.bot = bot;
        this.seat = bot.seat();
        this.overmind = new TacticalBot(ScenarioQuery.UNPLAYED_OVERMIND, CatalogFixtures.m1Stub(), PolicyProfile.DEFAULT, seat.leader().hashCode(),
                TacticalBot.Budget.MEDIUM);
        this.journal = journal;
        this.pacing = pacing;
        this.pollInterval = pollInterval;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.memory = SeatMemory.fresh(seat);
        this.clock = new TurnClock(seat.leader(), System::nanoTime);
    }

    /** Before {@link #bootstrap}, so that nothing is missed. */
    void audience(Audience audience) {
        this.audience = audience;
    }

    public PlayerId seat() {
        return seat;
    }

    /** How long the seat may think now if it is to make its moves before its clock runs out; empty without a turn timer. */
    Optional<Duration> timeToThink() {
        try {
            Thread.sleep(clock.unsettled());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return clock.toThink();
    }

    public boolean streamConnected() {
        return streamConnected;
    }

    /** Age of the newest event seen on the stream — the readiness signal of docs/architecture.md §7.4. */
    public Duration lastEventAge() {
        return Duration.ofNanos(System.nanoTime() - lastEventAtNanos.get());
    }

    public int rejections() {
        return rejections;
    }

    /** {@code GET /api/meta}, {@code GET /api/view}, then the event stream from the view's watermark. */
    public void bootstrap() throws IOException, InterruptedException {
        JsonNode meta = getJson("api/meta", true);
        boolean seated = false;
        for (JsonNode p : meta.get("players")) {
            seated |= p.textValue().equals(seat.leader());
        }
        if (!seated) {
            throw new IllegalStateException("seat " + seat.leader() + " is not in this game's roster: " + meta.get("players"));
        }
        WireCodec.ViewSnapshot snapshot = WireCodec.decodeViewEnvelope(getJson("api/view", true));
        appliedSeq = snapshot.seq();
        lastEventSeq.set(snapshot.seq());
        openStream(snapshot.seq());
    }

    /** Plays until the game is over (or the client is closed), and waits for a server that is away: it may be restarting. */
    public Outcome run() throws IOException, InterruptedException {
        while (true) {
            try {
                return play();
            } catch (UnexpectedAnswer | JsonProcessingException e) {
                throw e;
            } catch (IOException e) {
                if (closed.get()) {
                    return new Outcome("CLOSED", commands, rejections, appliedSeq); // closing cut the request short
                }
                if (away == 0) {
                    System.out.println("ai-brain: the game server is away (" + e + "); waiting for it");
                }
                away = Math.clamp(away * 2, RECONNECT_MS, LONGEST_RECONNECT_MS);
                Thread.sleep(away);
            }
        }
    }

    private Outcome play() throws IOException, InterruptedException {
        settle();
        while (!closed.get()) {
            drainEvents();
            boolean over = gameOver();
            if (away > 0) {
                System.out.println("ai-brain: the game server is back");
                away = 0;
            }
            if (over) {
                WireCodec.ViewSnapshot last = WireCodec.decodeViewEnvelope(getJson("api/view", true));
                catchUp(last.seq());
                return new Outcome("GAME_OVER", commands, rejections, appliedSeq);
            }
            List<Command> legal = CommandKinds.choices(WireCodec.decodeLegalCommands(getJson("api/legal-commands", true)));
            if (CommandKinds.waits(legal)) {
                prepare();
                WireCodec.EventEnvelope woke = events.poll(pollInterval.toMillis(), TimeUnit.MILLISECONDS);
                if (woke != null) {
                    receive(woke);
                }
                continue;
            }
            WireCodec.ViewSnapshot snapshot = WireCodec.decodeViewEnvelope(getJson("api/view", true));
            catchUp(snapshot.seq());
            if (letsTheOthersChooseFirst(snapshot.view(), legal)) {
                continue;
            }
            SeatInput input = new SeatInput(snapshot.view(), legal, snapshot.seq());
            long t0 = System.nanoTime();
            // SCEN-BW-550: Jim Raynor's seat is asked as the Overmind when it decides for him.
            Decision decision = snapshot.view().player().equals(seat) ? bot.decide(input, memory)
                    : overmind.decide(input, SeatMemory.fresh(overmind.seat()));
            long wall = System.nanoTime() - t0;
            journal.record(record(snapshot.seq(), decision, wall));
            pace(decision, wall);
            submit(decision, legal, snapshot.seq());
        }
        return new Outcome("CLOSED", commands, rejections, appliedSeq);
    }

    /** Finds out whether the command that got no answer was carried out. If so the memory takes it in before its events, as in {@link #post}. */
    private void settle() throws IOException, InterruptedException {
        if (unanswered == null) {
            return;
        }
        if (WireCodec.decodeViewEnvelope(getJson("api/view", true)).seq() > unanswered.seq()) {
            memory = unanswered.remember().apply(memory);
            clock.moved();
            commands++;
        }
        unanswered = null;
    }

    /**
     * {@code VAR-BG-160}: AIs choose their factions last. Usually the server has already seen to it,
     * but in a new game this seat can have its turn before the server hears that an AI plays it.
     */
    private boolean letsTheOthersChooseFirst(PlayerView view, List<Command> legal) throws IOException, InterruptedException {
        if (!VariantQuery.letsAisChooseFactionsLast(view.state()) || SetupQuery.choosesFactionLast(view.state(), seat)
                || legal.stream().noneMatch(Command.ChooseFaction.class::isInstance)) {
            return false;
        }
        Command last = new Command.MoveFactionChoice(seat, true);
        // Refused only if the server was quicker, which the next look at the game shows.
        post(last, m -> m.afterCommand(last));
        return true;
    }

    /** By the rules, or because the game's time is up. */
    private boolean gameOver() throws IOException, InterruptedException {
        return getJson("api/status", false).get("phase").textValue().equals("GAME_OVER");
    }

    private boolean forfeited() throws IOException, InterruptedException {
        for (JsonNode player : getJson("api/status", false).path("forfeited")) {
            if (player.textValue().equals(seat.leader())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Asks the opponents whether this seat may give up; if they agree, the server makes it forfeit.
     *
     * @return false if they are not asked: nobody can answer, or the server is from before such offers
     */
    boolean askToForfeit() throws IOException, InterruptedException {
        HttpResponse<String> response = send(HttpRequest.newBuilder(base.resolve("api/clocks/forfeit"))
                .header("Authorization", "Bearer " + token).timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.noBody()).build());
        return response.statusCode() == 200;
    }

    /** Lets the bot plan a round as soon as it begins, so that several AI seats think at the same time. */
    private void prepare() throws IOException, InterruptedException {
        if (memory.round() <= preparedRound) {
            return;
        }
        WireCodec.ViewSnapshot snapshot = WireCodec.decodeViewEnvelope(getJson("api/view", true));
        catchUp(snapshot.seq());
        var stack = snapshot.view().state().flow().stack();
        // The others may play on without this seat.
        boolean out = WinQuery.isOut(snapshot.view().state(), seat);
        if (!out && !stack.isEmpty() && stack.get(0) instanceof Frame.PlanningFrame) {
            preparedRound = memory.round();
            bot.prepare(new SeatInput(snapshot.view(), List.of(), snapshot.seq()), memory);
        }
    }

    private void submit(Decision decision, List<Command> legal, long seq) throws IOException, InterruptedException {
        Optional<Rejection> rejection = post(decision.command(), m -> m.afterDecision(decision));
        if (rejection.isEmpty()) {
            commands++;
            consecutiveRejections = 0;
            return;
        }
        if (WireCodec.decodeViewEnvelope(getJson("api/view", true)).seq() > seq) {
            return; // the others moved on, or took a move back, while the bot thought
        }
        rejections++;
        consecutiveRejections++;
        System.err.println("REJECTED " + seat.leader() + " " + decision.command() + " -> " + rejection.get());
        if (consecutiveRejections > 3) {
            throw new IllegalStateException("the server refused four commands in a row; last: " + rejection.get());
        }
        Command safe = legal.get(0);
        if (!safe.equals(decision.command()) && post(safe, m -> m.afterCommand(safe)).isEmpty()) {
            commands++;
        }
    }

    /**
     * {@code POST /api/commands}: empty on success, the rejection on {@code 422}. On success the
     * memory takes in the command before the events it caused, the order {@link SeatMemory} is
     * written for: a reveal's event read first would pass for somebody else's doing, and the
     * command would then take the next order off the same stack.
     */
    private Optional<Rejection> post(Command command, UnaryOperator<SeatMemory> remember) throws IOException, InterruptedException {
        String body = WireCodec.encodeCommand(command).toString();
        for (int attempt = 0; ; attempt++) {
            HttpRequest request = HttpRequest.newBuilder(base.resolve("api/commands"))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(30))
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            unanswered = new Unanswered(remember, appliedSeq);
            HttpResponse<String> response = send(request);
            unanswered = null;
            switch (response.statusCode()) {
                case 200 -> {
                    clock.moved();
                    JsonNode envelope = WireCodec.mapper().readTree(response.body());
                    memory = remember.apply(memory);
                    long last = appliedSeq;
                    for (JsonNode e : envelope.get("events")) {
                        WireCodec.EventEnvelope event = WireCodec.decodeEventEnvelope(e);
                        receive(event);
                        last = Math.max(last, event.seq());
                    }
                    catchUp(last);
                    return Optional.empty();
                }
                case 422 -> {
                    return Optional.of(WireCodec.decodeRejectionEnvelope(WireCodec.mapper().readTree(response.body())));
                }
                case 503 -> {
                    if (attempt >= 5) {
                        throw new IOException("server unavailable after " + attempt + " retries");
                    }
                    Thread.sleep(200L * (attempt + 1));
                }
                case 409 -> {
                    if (gameOver() || forfeited()) {
                        return Optional.empty(); // the game's time ran out meanwhile, or the others let this seat give up
                    }
                    throw new IllegalStateException("the server takes no more commands from this seat: " + response.body());
                }
                case 401, 403 -> throw new IllegalStateException("seat token refused (" + response.statusCode() + ")");
                default -> throw new UnexpectedAnswer("POST /api/commands -> " + response.statusCode() + ": " + response.body());
            }
        }
    }

    private void pace(Decision decision, long alreadySpentNanos) throws InterruptedException {
        long minimum = clock.hurries() ? 0 : pacing.forCluster(decision.cluster());
        long remaining = minimum - alreadySpentNanos / 1_000_000;
        if (remaining > 0) {
            Thread.sleep(remaining);
        }
    }

    private void drainEvents() {
        List<WireCodec.EventEnvelope> batch = new ArrayList<>();
        events.drainTo(batch);
        batch.forEach(this::receive);
    }

    /** Takes an event from the stream or a command response and applies every event that is next in line. */
    private void receive(WireCodec.EventEnvelope envelope) {
        if (envelope.seq() > appliedSeq) {
            early.put(envelope.seq(), envelope);
        }
        while (!early.isEmpty() && early.firstKey() == appliedSeq + 1) {
            applyNext();
        }
    }

    private void applyNext() {
        WireCodec.EventEnvelope next = early.pollFirstEntry().getValue();
        memory = memory.afterEvent(next.event());
        appliedSeq = next.seq();
        audience.onEvent(next.event());
    }

    /**
     * Brings the memory up to {@code seq}. The view and a command's response can be ahead of the
     * stream; deciding on one with a memory that lags, or skipping what the stream still owes,
     * loses a round's start and with it the round's plan.
     */
    private void catchUp(long seq) throws InterruptedException {
        long deadline = System.nanoTime() + STREAM_LAG.toNanos();
        while (appliedSeq < seq) {
            WireCodec.EventEnvelope next = events.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (next != null) {
                receive(next);
            } else if (!early.isEmpty() && early.firstKey() <= seq) {
                System.err.println("events " + (appliedSeq + 1) + " to " + (early.firstKey() - 1) + " never arrived");
                applyNext();
            } else {
                System.err.println("events " + (appliedSeq + 1) + " to " + seq + " never arrived");
                appliedSeq = seq;
            }
        }
    }

    // --- the in-game chat -----------------------------------------------------------------------------

    @Override
    public PlayerView view() throws IOException, InterruptedException {
        return WireCodec.decodeViewEnvelope(getJson("api/view", true)).view();
    }

    @Override
    public Optional<List<TableChat.ChatMessage>> chatAfter(long id) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(base.resolve("api/chat?after=" + id))
                .header("Authorization", "Bearer " + token).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404) {
            return Optional.empty(); // a server from before the chat
        }
        if (response.statusCode() != 200) {
            throw new IOException("GET api/chat -> " + response.statusCode());
        }
        List<TableChat.ChatMessage> messages = new ArrayList<>();
        WireCodec.mapper().readTree(response.body()).get("messages").forEach(m -> messages.add(message(m)));
        return Optional.of(messages);
    }

    @Override
    public void say(String text) throws IOException, InterruptedException {
        String body = WireCodec.mapper().createObjectNode().put("text", text).put("ai", true).toString();
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(base.resolve("api/chat"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json").timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("POST api/chat -> " + response.statusCode());
        }
    }

    private static TableChat.ChatMessage message(JsonNode m) {
        return new TableChat.ChatMessage(m.get("id").longValue(), m.get("from").textValue(), m.path("ai").booleanValue(), m.get("text").textValue());
    }

    /** Sends the request, again after a wait for as long as the server answers {@code 429} (its limit per seat). */
    private HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        while (true) {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 429 || closed.get()) {
                return response;
            }
            Thread.sleep(retryAfterMs(response));
        }
    }

    /** {@code Retry-After} in seconds, at most a minute; one second when it is absent or a date. */
    private static long retryAfterMs(HttpResponse<?> response) {
        try {
            long seconds = Long.parseLong(response.headers().firstValue("Retry-After").orElse("1").trim());
            return 1000L * Math.clamp(seconds, 0, 60);
        } catch (NumberFormatException e) {
            return 1000;
        }
    }

    private JsonNode getJson(String path, boolean authenticated) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(30)).GET();
        if (authenticated) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = send(builder.build());
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IllegalStateException("seat token refused for " + path + " (" + response.statusCode() + ")");
        }
        if (response.statusCode() == 503) {
            throw new IOException("GET " + path + " -> 503");
        }
        if (response.statusCode() != 200) {
            throw new UnexpectedAnswer("GET " + path + " -> " + response.statusCode() + ": " + response.body());
        }
        return WireCodec.mapper().readTree(response.body());
    }

    // --- the SSE stream -------------------------------------------------------------------------------

    private void openStream(long fromSeq) {
        streamThread = new Thread(() -> streamLoop(fromSeq), "sse-" + seat.leader());
        streamThread.setDaemon(true);
        streamThread.start();
    }

    private void streamLoop(long fromSeq) {
        long resumeFrom = fromSeq;
        long pause = RECONNECT_MS;
        while (!closed.get()) {
            try {
                HttpRequest request = HttpRequest.newBuilder(base.resolve("api/events"))
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "text/event-stream")
                        .header("Last-Event-ID", Long.toString(resumeFrom))
                        .GET().build();
                HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() != 200) {
                    Thread.sleep(500);
                    continue;
                }
                streamConnected = true;
                pause = RECONNECT_MS;
                audience.onConnected();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String id = null;
                    StringBuilder data = new StringBuilder();
                    String line;
                    while (!closed.get() && (line = reader.readLine()) != null) {
                        lastEventAtNanos.set(System.nanoTime());
                        if (line.isEmpty()) {
                            if (data.length() > 0) {
                                dispatch(id, data.toString());
                                if (id != null) {
                                    resumeFrom = Math.max(resumeFrom, Long.parseLong(id.trim()));
                                }
                            }
                            id = null;
                            data.setLength(0);
                        } else if (line.startsWith("id:")) {
                            id = line.substring(3).trim();
                        } else if (line.startsWith("data:")) {
                            data.append(line.substring(5).trim());
                        }
                        // lines starting with ':' are keepalive comments
                    }
                }
            } catch (IOException e) {
                // reconnect below
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                streamConnected = false;
            }
            try {
                Thread.sleep(pause);
                pause = Math.min(pause * 2, LONGEST_RECONNECT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void dispatch(String id, String data) {
        try {
            JsonNode node = WireCodec.mapper().readTree(data);
            if (node.has("event")) {
                WireCodec.EventEnvelope envelope = WireCodec.decodeEventEnvelope(node);
                lastEventSeq.set(envelope.seq());
                events.add(envelope);
            } else if (node.has("message")) {
                audience.onChat(message(node.get("message")));
            } else if (node.has("clocks")) {
                clock.update(node.get("clocks"));
            }
            // A "bootstrap-required" control frame is handled by the next /api/view read, which the
            // run loop performs before every decision anyway.
        } catch (IOException | RuntimeException e) {
            System.err.println("unreadable event frame (" + e.getMessage() + "): " + data);
        }
    }

    private DecisionRecord record(long seq, Decision decision, long wall) {
        List<DecisionRecord.ScoredCandidate> candidates = new ArrayList<>();
        int shown = 0;
        for (Candidate c : decision.candidates()) {
            if (shown++ >= 16) {
                break;
            }
            candidates.add(new DecisionRecord.ScoredCandidate(brief(c.command()), c.score()));
        }
        return new DecisionRecord(seat, seq, memory.round(), decision.cluster(), decision.provider(),
                brief(decision.command()), candidates, decision.playInstance(), wall);
    }

    private static String brief(Command c) {
        String s = c.toString();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    @Override
    public void close() {
        closed.set(true);
        if (streamThread != null) {
            streamThread.interrupt();
        }
        http.shutdownNow();
    }

    /** A view the health endpoint can report. */
    public static String describe(PlayerView view) {
        return view.state().flow().stack().isEmpty() ? "<empty>" : view.state().flow().stack().get(0).getClass().getSimpleName();
    }
}
