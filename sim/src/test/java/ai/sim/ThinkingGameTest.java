package ai.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Choice;
import ai.api.NoteChange;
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
        int plans;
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
            List<NoteChange> lessons = r.callKind() != CallKind.DEEP ? List.of()
                    : List.of(new NoteChange(NoteChange.Action.ADD, 0, 0, "battles", Notebook.Scope.ANY, "lesson of round " + ++plans, ""));
            return Answer.of(new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), new RoundPlan(plan.goal(), plan.orders(), plan.notes(), lessons),
                    Usage.NONE, ""));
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

        List<NoteChange> notes = ((PlanSeat) story.bots().get(new PlayerId("player1"))).notes().all();
        assertEquals(List.of("lesson of round 1", "lesson of round 2", "lesson of round 3"), notes.stream().map(NoteChange::text).toList());
        assertTrue(dice.asked("you have written in the notebook") > rounds, "it sees what it wrote");
        assertTrue(dice.asked("CONFIRM or CONTRADICT that note") >= rounds - 1, "after every round it judges the notes it was given");
    }
}
