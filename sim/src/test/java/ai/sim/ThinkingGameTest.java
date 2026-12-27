package ai.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Choice;
import ai.api.GameReview;
import ai.api.Json;
import ai.api.Notebook;
import ai.api.Plan;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.brain.seat.Bot;
import ai.strategist.client.StrategistClient;
import ai.strategist.seat.PlanSeat;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Whole games with a strategist who answers at once: he is asked at every decision that matters, and any answer of his can be played. */
class ThinkingGameTest {

    /** Plays the plan at hand and picks at random. */
    private static final class Dice implements StrategistClient, Arena.BotFactory {
        final List<SituationReport> asked = new ArrayList<>();
        final List<PlanSeat.Thought> thoughts = new ArrayList<>();
        final List<GameReview> reviews = new ArrayList<>();
        final Random random;

        Dice(long seed) {
            this.random = new Random(seed);
        }

        @Override
        public Answer ask(SituationReport r, Duration patience) {
            asked.add(r);
            if (r.callKind() == CallKind.CHOICE) {
                List<Integer> picks = new ArrayList<>();
                for (int i = 0; i < 1 + random.nextInt(r.question().most()); i++) {
                    picks.add(1 + random.nextInt(r.question().options().size()));
                }
                return Answer.of(new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), RoundPlan.empty(), new Choice("dice", picks), Usage.NONE, ""));
            }
            RoundPlan plan = r.callKind() == CallKind.DEEP && !r.candidates().isEmpty() ? Json.read(r.candidates().get(0).command(), RoundPlan.class)
                    : r.lastPlan().map(Plan::plan).orElse(RoundPlan.empty());
            return Answer.of(new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), plan, Usage.NONE, ""));
        }

        @Override
        public GameReview.Answer review(GameReview review, Duration patience) {
            reviews.add(review);
            return GameReview.Answer.of(List.of());
        }

        @Override
        public Bot create(PlayerId seat, Catalog catalog, long seed) {
            return new PlanSeat(seat, catalog, seed, this, "g", Duration.ofSeconds(60), thoughts::add);
        }

        @Override
        public String name() {
            return "dice";
        }

        long asked(String text) {
            return asked.stream().filter(r -> (r.delta() + r.question().text()).contains(text)).count();
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {4, 5, 6})
    void everyAnswerCanBePlayed(long seed) {
        Dice dice = new Dice(seed);
        GameStory.Story story = GameStory.play(Arena.Config.of(2, seed, true), List.of(dice, PlanSeatFactory.withoutStrategist()));
        assertEquals(0, story.rejections(), () -> String.join("\n", story.lines()));
        assertTrue(story.finished());
        assertEquals(List.of(), dice.thoughts.stream().filter(t -> !t.answered()).toList());
        long rounds = dice.asked.stream().filter(r -> r.callKind() == CallKind.DEEP).count();
        assertTrue(dice.asked("You place your next order now") >= 2 * rounds, "before the orders after the first");
        assertTrue(dice.asked("You execute one of your orders now") >= 2 * rounds, "before every reveal");
        assertTrue(dice.asked("Setup: ") >= 2, "the starting position");
        assertTrue(dice.asked("You choose a Leadership card") >= 1, "the Leadership card");

        PlanSeat seat = (PlanSeat) story.bots().get(new PlayerId("player1"));
        assertTrue(seat.lookBack(Notebook.EMPTY, Duration.ofSeconds(1)).answered());
        GameReview review = dice.reviews.get(0);
        assertEquals(1, review.opponents().size());
        String record = review.record();
        for (long round = 1; round <= rounds; round++) {
            assertTrue(record.contains("=== Round " + round + "\n"), "round " + round + " in\n" + record);
        }
        assertTrue(record.contains("You choose a Leadership card") && record.contains("Your plan for the round: "), record);
        String end = record.substring(record.indexOf("=== The game is over"));
        assertTrue(end.contains("You won. Winners: player1 (") || end.contains("You lost. Winners: player2 ("), end);
        assertTrue(record.length() < 120_000, () -> "a two player game fits: " + record.length());
    }
}
