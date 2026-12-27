package ai.app;

import ai.api.TableTalk;
import ai.brain.board.Board;
import ai.brain.board.BoardText;
import ai.brain.seat.BattleLog;
import ai.strategist.client.StrategistClient;
import engine.catalog.Catalog;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.view.PlayerView;
import engine.view.RedactedEvent;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The seat in the in-game chat: answers what people write and comments on its own luck. Runs beside
 * the game on its own thread, so that the chat never holds up a move, and hands the planner no more
 * than a short hint.
 *
 * <p>Only people get answers, or AI players would keep each other talking. However much is written,
 * it asks at most every {@link #PAUSE} and {@link #PER_ROUND} times a round, and passes on at most
 * {@link #HINTS_PER_ROUND} hints; the strategist enforces the chat's share of the token cap on top.
 */
final class TableChat implements Audience, Runnable {

    /** The seat's line to the game server. */
    interface Table {
        /** Messages after this id, or empty if the server has no chat. */
        Optional<List<ChatMessage>> chatAfter(long id) throws IOException, InterruptedException;

        void say(String text) throws IOException, InterruptedException;

        PlayerView view() throws IOException, InterruptedException;
    }

    record ChatMessage(long id, String from, boolean ai, String text) {
    }

    /** Lets a player finish what comes in several messages. */
    static final Duration QUIET = Duration.ofSeconds(2);
    /** Several AI players answer one after the other, each knowing what the one before said. */
    static final Duration STAGGER = Duration.ofSeconds(2);
    /** Nobody keeps the seat from answering by writing without a break. */
    static final Duration LONGEST_QUIET = Duration.ofSeconds(10);
    private static final Duration SEATING = Duration.ofSeconds(5);
    static final Duration PAUSE = Duration.ofSeconds(3);
    static final int PER_ROUND = 40;
    static final int MOMENTS_PER_ROUND = 4;
    static final int HINTS_PER_ROUND = 3;
    static final String BUSY = "Enough talk for this round, I have a war to run.";
    static final String SPENT = "That was all the small talk I had for this game. Let the units speak.";

    private static final int SHOWN_MESSAGES = 20;
    private static final int FAILURES = 3;
    private static final Duration PATIENCE = Duration.ofSeconds(40);
    private static final Duration NOTHING_TO_DO = Duration.ofHours(1);

    private final PlayerId seat;
    private final Catalog catalog;
    private final Table table;
    private final StrategistClient strategist;
    private final Consumer<String> hints;
    private final String gameId;
    private final LongSupplier nanos;

    private final List<ChatMessage> chat = new ArrayList<>();
    /** The newest message heard, and the newest when the connection was last lost: what came after that may be missing. */
    private long readTo;
    private long missedFrom;
    /** The newest message the strategist has seen. */
    private long answeredTo;
    private boolean behind;
    /** Whether the server has a chat and this seat has read it. */
    private boolean joined;
    private boolean introduced;
    private boolean closed;
    private boolean outOfTokens;
    private boolean excused;
    private boolean woken;
    private boolean unanswered;
    private long firstUnanswered;
    private long lastWritten;
    private String moment = "";
    private long momentAt;
    private int moments;
    private int passedOn;
    private int calls;
    private int failedCalls;
    private Long lastCall;
    private int place;
    private BattleLog battles = BattleLog.NONE;

    TableChat(PlayerId seat, Catalog catalog, Table table, StrategistClient strategist, Consumer<String> hints, String gameId, LongSupplier nanos) {
        this.seat = seat;
        this.catalog = catalog;
        this.table = table;
        this.strategist = strategist;
        this.hints = hints;
        this.gameId = gameId;
        this.nanos = nanos;
    }

    // ---- what happens at the table -------------------------------------------------------------

    @Override
    public synchronized void onConnected() {
        behind = true;
        missedFrom = readTo;
        wake();
    }

    @Override
    public synchronized void onChat(ChatMessage message) {
        if (add(message)) {
            expectAnswer(message);
        }
    }

    /** Whether it is new; one that was missed can come after a later one. */
    private boolean add(ChatMessage message) {
        if (message.id() <= missedFrom || chat.stream().anyMatch(m -> m.id() == message.id())) {
            return false;
        }
        chat.add(message);
        chat.sort(Comparator.comparingLong(ChatMessage::id));
        if (chat.size() > SHOWN_MESSAGES) {
            chat.remove(0);
        }
        readTo = Math.max(readTo, message.id());
        return true;
    }

    private void expectAnswer(ChatMessage message) {
        if (!message.ai() && !message.from().equals(seat.leader())) {
            lastWritten = nanos.getAsLong();
            firstUnanswered = unanswered ? firstUnanswered : lastWritten;
            unanswered = true;
        }
        wake();
    }

    @Override
    public synchronized void onEvent(RedactedEvent event) {
        battles = battles.afterEvent(event);
        switch (event) {
            case RedactedEvent.PlanningPhaseBegan _ -> {
                calls = 0;
                moments = 0;
                passedOn = 0;
                failedCalls = 0;
                excused = false;
            }
            case RedactedEvent.BattleConcluded _ -> battles.thisRound().stream().reduce((a, b) -> b).flatMap(this::told).ifPresent(this::moment);
            case RedactedEvent.GameEnded ended -> {
                calls = 0;
                moments = 0;
                passedOn = 0;
                excused = false;
                moment("The game is over. " + (ended.winners().contains(seat) ? "You won!" : "You lost.") + " Winners: "
                        + ended.winners().stream().map(PlayerId::leader).sorted().collect(Collectors.joining(", ")) + ".");
            }
            default -> { }
        }
    }

    /** Told once the next round is planned, so that nothing said about it gives away a plan still in play. */
    synchronized void roundWentWrong(List<String> slips) {
        if (!slips.isEmpty()) {
            moment("In the round that just ended, this went wrong for you:\n- " + String.join("\n- ", slips.subList(0, Math.min(3, slips.size()))));
        }
    }

    private void moment(String what) {
        if (moments >= MOMENTS_PER_ROUND) {
            return;
        }
        if (moment.isEmpty()) {
            moments++;
        }
        moment = what;
        momentAt = nanos.getAsLong();
        wake();
    }

    private Optional<String> told(BattleLog.Battle b) {
        boolean ours = b.attacker().equals(seat);
        if (!ours && !b.defender().equals(seat)) {
            return Optional.empty();
        }
        PlayerId other = ours ? b.defender() : b.attacker();
        return Optional.of((ours ? "Your attack on " + other.leader() : other.leader() + "'s attack on you") + " at " + b.planet().name()
                + (b.taken() ? " took the area." : " was beaten back.") + " You lost " + units(b.lostBy(seat)) + ", " + other.leader() + " lost "
                + units(b.lostBy(other)) + ".");
    }

    private static String units(List<String> lost) {
        return lost.isEmpty() ? "nothing" : lost.stream().distinct().map(u -> lost.stream().filter(u::equals).count() + " " + u)
                .collect(Collectors.joining(" and "));
    }

    // ---- the seat's own thread -----------------------------------------------------------------

    @Override
    public void run() {
        try {
            while (true) {
                Duration rest;
                try {
                    rest = act();
                } catch (IOException | RuntimeException e) {
                    System.err.println("chat: " + e);
                    rest = PAUSE;
                }
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    if (!woken) {
                        wait(Math.max(1, rest.toMillis()));
                    }
                    woken = false;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    synchronized void close() {
        closed = true;
        wake();
    }

    private synchronized void wake() {
        woken = true;
        notifyAll();
    }

    /** What the seat reacts to. */
    private record Turn(List<TableTalk.Line> chat, String moment) {
    }

    /** Does what is due and says how long there is nothing more to do, unless something happens. */
    Duration act() throws IOException, InterruptedException {
        catchUp();
        if (!introduced()) {
            return SEATING;
        }
        Turn turn = null;
        synchronized (this) {
            if (!joined || outOfTokens || !unanswered && moment.isEmpty()) {
                return NOTHING_TO_DO;
            }
            long now = nanos.getAsLong();
            if (due() > now) {
                return Duration.ofNanos(due() - now);
            }
            if (calls < PER_ROUND && failedCalls < FAILURES) {
                calls++;
                lastCall = now;
                turn = new Turn(chat.stream().map(m -> new TableTalk.Line(m.from(), m.ai(), m.id() > answeredTo && !m.from().equals(seat.leader()), m.text()))
                        .toList(), moment);
            } else if (!unanswered || excused || failedCalls >= FAILURES) {
                dealtWith();
                return NOTHING_TO_DO;
            }
            excused |= turn == null;
            dealtWith();
        }
        if (turn == null) {
            table.say(BUSY);
        } else {
            speak(turn);
        }
        return Duration.ZERO;
    }

    /** When the seat wants to speak: after the others have finished, in its turn, and not too often. */
    private long due() {
        long turn = QUIET.toNanos() + STAGGER.toNanos() * place;
        long at = unanswered ? Math.min(lastWritten + turn, firstUnanswered + LONGEST_QUIET.toNanos() + STAGGER.toNanos() * place) : momentAt + turn;
        return lastCall == null ? at : Math.max(at, lastCall + PAUSE.toNanos());
    }

    private void dealtWith() {
        unanswered = false;
        moment = "";
        answeredTo = readTo;
    }

    /** Reads what was said while there was no connection. The first time that is history, and nobody waits for an answer to it. */
    private void catchUp() throws IOException, InterruptedException {
        long from;
        synchronized (this) {
            if (!behind) {
                return;
            }
            behind = false;
            from = missedFrom;
        }
        Optional<List<ChatMessage>> missed;
        try {
            missed = table.chatAfter(from);
        } catch (IOException e) {
            synchronized (this) {
                behind = true;
            }
            throw e;
        }
        if (missed.isEmpty()) {
            return;
        }
        synchronized (this) {
            boolean first = !joined;
            joined = true;
            for (ChatMessage message : missed.get()) {
                boolean isNew = add(message);
                if (first) {
                    answeredTo = isNew ? Math.max(answeredTo, message.id()) : answeredTo;
                } else if (isNew) {
                    expectAnswer(message);
                }
            }
        }
    }

    /** Whether everybody has a faction; before that nobody knows who plays what. The first time, the seat greets a new game. */
    private boolean introduced() throws IOException, InterruptedException {
        synchronized (this) {
            if (introduced || !joined) {
                return true;
            }
        }
        GameState state = table.view().state();
        List<String> seats = state.flow().turnOrder().stream().map(PlayerId::leader).sorted().toList();
        if (state.players().size() < seats.size()) {
            return false;
        }
        synchronized (this) {
            introduced = true;
            place = Math.max(0, seats.indexOf(seat.leader()));
            if (state.flow().round() <= 1 && chat.stream().noneMatch(m -> m.from().equals(seat.leader()))) {
                moment("The game is about to begin. Nobody has heard from you yet.");
            }
        }
        return true;
    }

    private void speak(Turn turn) throws IOException, InterruptedException {
        // The board as far as everybody can see it, and nothing else of what this seat knows.
        Board b = new Board(table.view(), catalog);
        Optional<PlayerId> ally = b.teammate(seat);
        TableTalk talk = new TableTalk(gameId, seat.leader(), b.faction(seat).name(),
                b.state().players().keySet().stream().filter(p -> !p.equals(seat) && !ally.equals(Optional.of(p))).map(PlayerId::leader).sorted().toList(),
                ally.map(PlayerId::leader).stream().toList(), BoardText.render(b), turn.moment(), turn.chat());
        TableTalk.Answer answer = strategist.talk(talk, PATIENCE);
        boolean asked = talk.chat().stream().anyMatch(TableTalk.Line::fresh);
        synchronized (this) {
            failedCalls = answer.why().isEmpty() ? 0 : failedCalls + 1;
            outOfTokens |= answer.spent();
        }
        if (answer.spent()) {
            if (asked) {
                table.say(SPENT);
            }
            return;
        }
        if (asked && !answer.hint().isBlank() && mayPassOn()) {
            hints.accept(answer.hint());
        }
        String line = presentable(answer.say());
        if (!line.isEmpty()) {
            table.say(line);
        }
    }

    private synchronized boolean mayPassOn() {
        return passedOn++ < HINTS_PER_ROUND;
    }

    /** One line of plain text without links, no longer than it should be. */
    static String presentable(String said) {
        String line = said.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}\\s]+", " ").trim();
        String lower = line.toLowerCase(Locale.ROOT);
        if (Stream.of("http:", "https:", "www.").anyMatch(lower::contains)) {
            return "";
        }
        if (line.length() <= TableTalk.SAY_LIMIT) {
            return line;
        }
        String cut = line.substring(0, TableTalk.SAY_LIMIT - 1);
        int space = cut.lastIndexOf(' ');
        return (space > 0 ? cut.substring(0, space) : cut) + "…";
    }
}
