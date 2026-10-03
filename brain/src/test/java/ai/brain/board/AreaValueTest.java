package ai.brain.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import engine.catalog.AreaDef;
import engine.catalog.PlanetDef;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * What {@link Board#areaValue} says an area is worth. Brood War's strategic areas
 * ({@code SPO-BW-037}) print no conquest point and no resource, so they need a worth of their own
 * or the bot never moves a unit onto one — and then its Special Order Pool ({@code SPO-BW-035})
 * never opens and every gold token it places is dead (issue ui-browser#69).
 */
class AreaValueTest {

    /** Every (planet, area) of a live game whose {@link AreaDef#strategic()} flag is set. */
    private static List<int[]> strategicAreasOf(GameState state, List<PlanetId> planets) {
        List<int[]> out = new ArrayList<>();
        for (int p = 0; p < planets.size(); p++) {
            PlanetDef def = Games.CATALOG.planets().get(new engine.catalog.PlanetDefId(planets.get(p).name()));
            for (int a = 0; a < def.areaCount(); a++) {
                if (def.areas().get(a).strategic()) {
                    out.add(new int[] {p, a});
                }
            }
        }
        return out;
    }

    private static Board boardOf(Games.Position pos, PlayerId seat) {
        return new Board(Games.ENGINE.viewFor(pos.state(), seat), Games.CATALOG);
    }

    @Test
    void aBroodWarStrategicAreaIsWorthMoreThanNothing() {
        // The first seeded Brood War galaxy that has a strategic area at all: which planets a seed
        // deals moves whenever the engine's Setup consumes its Rng differently (BW11's Event deck did).
        Board b = null;
        List<PlanetId> planets = List.of();
        List<int[]> strategic = List.of();
        for (long seed = 11; seed < 60 && strategic.isEmpty(); seed++) {
            Games.Position pos = Games.playUntil(seed, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
            b = boardOf(pos, pos.whoMayAct());
            planets = List.copyOf(b.placedPlanets());
            strategic = strategicAreasOf(pos.state(), planets);
        }
        assertTrue(!strategic.isEmpty(), "no seeded galaxy has a strategic area to check");
        final Board board = b;
        final List<PlanetId> placed = planets;

        for (int[] at : strategic) {
            PlanetId planet = placed.get(at[0]);
            AreaDef def = board.area(planet, at[1]);
            int printed = def.conquestPoints() * 8 + board.resourceOf(planet, at[1]).map(r -> r.capacity()).orElse(0);
            assertEquals(printed + Board.STRATEGIC_AREA_VALUE, board.areaValue(planet, at[1]),
                    () -> "strategic area " + planet.name() + "/" + at[1]);
            assertTrue(board.areaValue(planet, at[1]) > 0,
                    () -> "a strategic area the bot would never claim: " + planet.name() + "/" + at[1]);
        }
    }

    /** Under the base game no area is strategic, so the printed value is the whole story. */
    @Test
    void theBaseGameValuesOnlyWhatIsPrinted() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId seat = pos.whoMayAct();
        Board b = boardOf(pos, seat);
        for (PlanetId planet : b.placedPlanets()) {
            for (int a = 0; a < b.areaCount(planet); a++) {
                int printed = b.area(planet, a).conquestPoints() * 8
                        + b.resourceOf(planet, a).map(r -> r.capacity()).orElse(0);
                assertEquals(printed, b.areaValue(planet, a), planet.name() + "/" + a);
            }
        }
    }
}
