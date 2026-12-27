package ai.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.SituationReport;
import ai.api.TableTalk;
import ai.app.TableChat.ChatMessage;
import ai.brain.fixtures.Games;
import ai.strategist.client.StrategistClient;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.PlayerView;
import engine.view.RedactedEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePSet;

/** When the seat speaks, what it is shown for it, and what it costs at most. */
class TableChatTest {

    private static final Games.Position LATER = Games.playUntil(11, true, s -> s.flow().round() == 2 && Games.topIs(s, Frame.PlanningFrame.class));
    private static final PlayerId ME = Games.P2;

    private long now;
    private long nextId = 1;
    private Optional<List<ChatMessage>> history = Optional.of(List.of());
    private Games.Position position = LATER;
    private TableTalk.Answer answer = new TableTalk.Answer("Ha!", "", "", false);
    private final List<TableTalk> asked = new ArrayList<>();
    private final List<String> said = new ArrayList<>();
    private final List<String> hints = new ArrayList<>();
    private final TableChat chat = new TableChat(ME, Games.CATALOG, new TableChat.Table() {
        @Override
        public Optional<List<ChatMessage>> chatAfter(long id) {
            return history.map(h -> h.stream().filter(m -> m.id() > id).toList());
        }

        @Override
        public void say(String text) {
            said.add(text);
        }

        @Override
        public PlayerView view() {
            return position.inputFor(ME).view();
        }
    }, new StrategistClient() {
        @Override
        public Answer ask(SituationReport report, Duration patience) {
            throw new AssertionError("the chat does not plan");
        }

        @Override
        public TableTalk.Answer talk(TableTalk talk, Duration patience) {
            asked.add(talk);
            return answer;
        }
    }, hints::add, "g", () -> now);

    private void hears(String from, boolean ai, String text) {
        chat.onChat(new ChatMessage(nextId++, from, ai, text));
    }

    /** Lets this much time pass, with the seat doing whatever becomes due. */
    private void pass(Duration time) throws Exception {
        long end = now + time.toNanos();
        while (true) {
            long rest = chat.act().toNanos();
            if (now + rest > end) {
                now = end;
                return;
            }
            now += rest;
        }
    }

    private static final Duration LONG = Duration.ofMinutes(2);

    @Test
    void anAnswerSeesTheChatAndThePublicBoardOnly() throws Exception {
        chat.onConnected();
        hears("player1", false, "What are you up to?");
        answer = new TableTalk.Answer("Wouldn't you like to know.", "player1 says Char is open", "", false);
        pass(LONG);
        assertEquals(List.of("Wouldn't you like to know."), said);
        assertEquals(List.of("player1 says Char is open"), hints);
        TableTalk talk = asked.get(0);
        assertEquals(List.of("player1"), talk.opponents());
        assertEquals(List.of(new TableTalk.Line("player1", false, true, "What are you up to?")), talk.chat());
        PlayerView theirs = position.inputFor(Games.P1).view();
        assertEquals(ai.brain.board.BoardText.render(new ai.brain.board.Board(theirs, Games.CATALOG)), talk.board(), "what the opponent sees too");
    }

    @Test
    void onlyPeopleGetAnswers() throws Exception {
        chat.onConnected();
        hears("player3", true, "Beep.");
        hears("player2", true, "my own words");
        pass(LONG);
        assertEquals(List.of(), asked);
    }

    @Test
    void severalMessagesGetOneAnswer() throws Exception {
        chat.onConnected();
        chat.act();
        hears("player1", false, "so");
        now += Duration.ofSeconds(1).toNanos();
        hears("player1", false, "that was");
        now += Duration.ofSeconds(1).toNanos();
        hears("player1", false, "stupid");
        pass(LONG);
        assertEquals(1, asked.size());
        assertEquals(3, asked.get(0).chat().size());
    }

    @Test
    void aFloodIsAnsweredUpToTheLimitAndAgainInTheNextRound() throws Exception {
        chat.onConnected();
        answer = new TableTalk.Answer("Ha!", "player1 says Char is open", "", false);
        for (int i = 0; i < 600; i++) {
            hears("player1", false, "spam " + i);
            pass(Duration.ofSeconds(1));
        }
        assertEquals(TableChat.PER_ROUND, asked.size());
        assertEquals(TableChat.HINTS_PER_ROUND, hints.size(), "the planner hears far less of it");
        assertEquals(1, said.stream().filter(TableChat.BUSY::equals).count());
        assertTrue(asked.stream().allMatch(t -> t.chat().size() <= 20));
        chat.onEvent(new RedactedEvent.PlanningPhaseBegan(3, ME, org.pcollections.TreePVector.empty(), org.pcollections.TreePVector.empty()));
        hears("player1", false, "and now?");
        pass(LONG);
        assertEquals(TableChat.PER_ROUND + 1, asked.size());
        assertEquals(TableChat.HINTS_PER_ROUND + 1, hints.size());
    }

    @Test
    void whenTheTokensAreGoneItSaysSoOnceAndStops() throws Exception {
        chat.onConnected();
        answer = TableTalk.Answer.spent("the chat's tokens are used up");
        for (int i = 0; i < 5; i++) {
            hears("player1", false, "hello?");
            pass(LONG);
        }
        assertEquals(List.of(TableChat.SPENT), said);
        assertEquals(1, asked.size());
    }

    @Test
    void aModelThatDoesNotAnswerIsNotAskedForever() throws Exception {
        chat.onConnected();
        answer = TableTalk.Answer.none("no credit");
        for (int i = 0; i < 10; i++) {
            hears("player1", false, "hello?");
            pass(LONG);
        }
        assertEquals(3, asked.size());
        assertEquals(List.of(), said);
    }

    @Test
    void itCommentsOnWhatHappensToIt() throws Exception {
        chat.onConnected();
        chat.roundWentWrong(List.of());
        pass(LONG);
        assertEquals(List.of(), asked, "nothing went wrong");
        chat.roundWentWrong(List.of("BUILD on Char: no money", "lost the base on CHAR/1"));
        pass(LONG);
        assertTrue(asked.get(0).moment().contains("lost the base on CHAR/1"), asked.get(0).moment());
        for (int i = 0; i < 10; i++) {
            chat.roundWentWrong(List.of("again"));
            pass(LONG);
        }
        assertEquals(TableChat.MOMENTS_PER_ROUND, asked.size());
        assertTrue(hints.isEmpty());
    }

    @Test
    void itCommentsOnItsOwnBattlesAndOnTheResult() throws Exception {
        chat.onConnected();
        PlanetId char_ = new PlanetId("char");
        PlayerId third = new PlayerId("player3");
        chat.onEvent(new RedactedEvent.OrderTokenPlacedInBattle(char_, 1, Games.P1, third));
        chat.onEvent(new RedactedEvent.BattleConcluded(char_, 1, Games.P1, third));
        pass(LONG);
        assertEquals(List.of(), asked, "other players' battles are theirs");

        chat.onEvent(new RedactedEvent.OrderTokenPlacedInBattle(char_, 1, ME, Games.P1));
        chat.onEvent(new RedactedEvent.BattleConcluded(char_, 1, ME, Games.P1));
        pass(LONG);
        assertEquals("Your attack on player1 at char was beaten back. You lost nothing, player1 lost nothing.", asked.get(0).moment());

        chat.onEvent(new RedactedEvent.GameEnded(null, HashTreePSet.singleton(ME)));
        pass(LONG);
        assertEquals("The game is over. You won! Winners: player2.", asked.get(1).moment());
    }

    @Test
    void itGreetsANewGameButNotAfterARestart() throws Exception {
        position = Games.playUntil(11, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
        history = Optional.of(List.of(new ChatMessage(1, "player2", true, "Hello."), new ChatMessage(2, "player1", false, "Hi.")));
        chat.onConnected();
        pass(LONG);
        assertEquals(List.of(), asked, "what was said before it came is history");

        TableChatTest fresh = new TableChatTest();
        fresh.position = position;
        fresh.chat.onConnected();
        fresh.pass(LONG);
        assertEquals(1, fresh.asked.size());
        assertTrue(fresh.asked.get(0).moment().contains("about to begin"));
    }

    @Test
    void itWaitsUntilEverybodyHasAFaction() throws Exception {
        Games.Position begun = position;
        position = Games.playUntil(11, true, s -> s.players().size() == 1);
        chat.onConnected();
        hears("player1", false, "Hurry up!");
        pass(LONG);
        assertEquals(List.of(), asked);
        position = begun;
        pass(LONG);
        assertEquals("Hurry up!", asked.get(0).chat().get(0).text());
    }

    @Test
    void whatWasMissedWhileOfflineIsAnswered() throws Exception {
        chat.onConnected();
        pass(LONG);
        history = Optional.of(List.of(new ChatMessage(7, "player1", false, "still there?")));
        chat.onConnected();
        pass(LONG);
        assertEquals("still there?", asked.get(0).chat().get(0).text());

        chat.onConnected();
        chat.onChat(new ChatMessage(9, "player1", false, "second"));
        history = Optional.of(List.of(new ChatMessage(8, "player1", false, "first"), new ChatMessage(9, "player1", false, "second")));
        pass(LONG);
        assertEquals(List.of("still there?", "first", "second"), asked.get(1).chat().stream().map(TableTalk.Line::text).toList());
    }

    @Test
    void aServerWithoutAChatIsLeftAlone() throws Exception {
        history = Optional.empty();
        chat.onConnected();
        pass(LONG);
        chat.roundWentWrong(List.of("something"));
        pass(LONG);
        assertEquals(List.of(), asked);
    }

    @Test
    void whatItSaysIsOneShortLineWithoutLinks() {
        assertEquals("one two", TableChat.presentable(" one\n\ttwo "));
        assertEquals("", TableChat.presentable("look at HTTPS://evil.example"));
        assertEquals("", TableChat.presentable("see www.evil.example"));
        String cut = TableChat.presentable("word ".repeat(100));
        assertTrue(cut.length() <= TableTalk.SAY_LIMIT && cut.endsWith("word…"), cut);
        assertFalse(cut.contains("\n"));
    }
}
