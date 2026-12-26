package ai.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import engine.state.OrderType;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Whole games of the AI against itself: every command legal, and its orders do something. */
class GameStoryTest {

    @Test
    void theAiMakesItsOrdersCount() {
        GameStory.Story story = GameStory.play(Arena.Config.of(2, 91000, true),
                List.of(PlanSeatFactory.withoutStrategist(), PlanSeatFactory.withoutStrategist()));
        String text = String.join("\n", story.lines());
        assertTrue(story.finished(), text);
        assertEquals(0, story.rejections(), text);
        List<GameStory.Turn> mobilizes = story.turns().stream().filter(t -> t.order().equals(OrderType.MOBILIZE.name())).toList();
        List<GameStory.Turn> idle = story.turns().stream().filter(t -> !t.traded() && t.did().isEmpty()).toList();
        assertTrue(!mobilizes.isEmpty(), text);
        // An opponent can still spoil an order; more than one in twenty would be the AI's own doing.
        assertTrue(idle.size() * 20 <= story.turns().size(), () -> idle.size() + " of " + story.turns().size() + " orders did nothing: " + idle);
    }
}
