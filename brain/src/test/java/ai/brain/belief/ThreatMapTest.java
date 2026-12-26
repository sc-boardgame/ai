package ai.brain.belief;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.query.UnitQuery;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What the enemy can land with: his units, each once. */
class ThreatMapTest {

    /**
     * With both players' transports on one route our own units counted as a threat to us, and two of
     * his transports between the same two planets counted his units twice.
     */
    @Test
    void noUnitCountsTwiceAndNoneOfOurOwn() {
        AtomicInteger sharedRoutes = new AtomicInteger();
        for (long seed = 1; seed <= 12; seed++) {
            Games.playUntil(seed, true, Games::isOver, 400, (state, seat, input, memory, decision) -> {
                Board b = new Board(input.view(), Games.CATALOG);
                ThreatMap threats = ThreatMap.forPlayer(b, seat);
                long enemies = b.state().units().values().stream().filter(u -> !UnitQuery.controllerOf(u).equals(seat)).count();
                for (PlanetId p : b.placedPlanets()) {
                    assertTrue(threats.at(p).units() <= enemies, () -> threats.at(p) + " on " + p + " of " + enemies + " enemy units");
                    PlayerId enemy = b.opponents().get(0);
                    if (b.transportRoutesOf(seat, p).stream().anyMatch(b.transportRoutesOf(enemy, p)::contains)) {
                        sharedRoutes.incrementAndGet();
                    }
                    if (b.enemyUnitsOn(p).isEmpty() && b.transportRoutesOf(enemy, p).stream().flatMap(r -> b.routePlanets(r).stream())
                            .allMatch(o -> b.unitsOf(enemy, o).isEmpty()) && b.heldOnLeadershipCards(enemy).isEmpty()) {
                        assertTrue(threats.at(p).units() == 0, () -> "nobody can land on " + p + ", but " + threats.at(p));
                    }
                }
            });
        }
        assertTrue(sharedRoutes.get() > 0, "no game had both players' transports on one route");
    }
}
