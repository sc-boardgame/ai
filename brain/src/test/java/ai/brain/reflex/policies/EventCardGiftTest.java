package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.catalog.CatalogFixtures;
import engine.command.EventCardResolution;
import engine.state.EventCardId;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.UnitId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.pcollections.HashTreePSet;

/** Units from an Event card that only fit if units of ours are destroyed for them. */
class EventCardGiftTest {

    private static final EventCardId REINFORCEMENTS = Games.CATALOG.eventCards().entrySet().stream()
            .filter(c -> c.getValue().printedName().equals("Reinforcements")).findFirst().orElseThrow().getKey();

    @Test
    void theUnitsDestroyedCountAgainstTheGift() {
        Games.Position at = Games.playUntil(21, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
        Board b = new Board(at.inputFor(Games.P1).view(), Games.CATALOG);
        PlanetId home = at.state().bases().values().stream().filter(x -> x.id().owner().equals(Games.P1)).findFirst().orElseThrow().planet();
        UnitId marine = new UnitId(Games.P1, CatalogFixtures.TERRAN_MARINE, 0);
        UnitId tank = new UnitId(Games.P1, CatalogFixtures.TERRAN_SIEGE_TANK, 0);

        double free = value(b, home);
        double one = value(b, home, marine);
        double all = value(b, home, marine, tank);

        assertTrue(one < free && one > free - 6, "a Marine for a Marine and a Siege Tank: " + one + " of " + free);
        assertTrue(6.5 + all < 0, "the same two units again: " + all); // the card is declined
    }

    private static double value(Board b, PlanetId planet, UnitId... destroyed) {
        return RegroupingPolicy.resolutionValue(b, Map.of(REINFORCEMENTS,
                new EventCardResolution.GainUnitsChoice(0, planet, 0, HashTreePSet.from(List.of(destroyed)))));
    }
}
