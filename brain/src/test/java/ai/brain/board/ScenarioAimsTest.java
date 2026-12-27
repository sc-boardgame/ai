package ai.brain.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import engine.catalog.Faction;
import engine.query.ScenarioQuery;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.UnitLocation;
import engine.state.Variant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Each side of a scenario heads for what wins it the game. */
class ScenarioAimsTest {

    private static GameState firstPlanning(int players, Variant scenario) {
        return Games.playUntil(Games.newGame(3, true, players, scenario), 3, s -> Games.topIs(s, Frame.PlanningFrame.class),
                Integer.MAX_VALUE, (state, seat, input, memory, decision) -> {
                }).state();
    }

    private static Board as(GameState state, Faction faction) {
        PlayerId player = ScenarioQuery.playerOf(state, faction).orElseThrow();
        return new Board(Games.ENGINE.viewFor(state, player), Games.CATALOG);
    }

    @Test
    void noAimsWithoutAScenario() {
        Games.Position pos = Games.playUntil(3, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
        Board b = new Board(Games.ENGINE.viewFor(pos.state(), Games.P1), Games.CATALOG);
        assertEquals(List.of(), ScenarioAims.destinations(b));
        assertEquals(0, ScenarioAims.progress(b, Games.P1));
        assertEquals(1, ScenarioAims.timeLeft(b, Games.P1));
    }

    @Test
    void theOvermindsAreaIsTakenByOneSideAndKeptByTheOther() {
        GameState state = firstPlanning(3, Variant.EYE_OF_THE_STORM);
        UnitLocation.InArea area = ScenarioQuery.overmindArea(state).orElseThrow();
        Board raynor = as(state, Faction.RAYNOR);
        Board overmind = as(state, Faction.OVERMIND);
        assertEquals(List.of(area.planet()), ScenarioAims.destinations(raynor));
        assertEquals(List.of(area.areaIndex()), ScenarioAims.toTake(raynor, area.planet()));
        assertEquals(List.of(), ScenarioAims.destinations(overmind));
        assertTrue(ScenarioAims.worth(overmind, overmind.me(), area.planet(), area.areaIndex()) > 0);
    }

    @Test
    void theSeekersGoForTheCrystalsAndTheOthersForTheHeroes() {
        GameState state = firstPlanning(4, Variant.QUEST_FOR_URAJ_AND_KHALIS);
        Board kerrigan = as(state, Faction.KERRIGAN);
        List<PlanetId> crystals = ScenarioAims.destinations(kerrigan);
        assertEquals(2, crystals.size());
        Board mengsk = as(state, Faction.MENGSK);
        assertEquals(1, ScenarioAims.timeLeft(mengsk, mengsk.me()));
        assertTrue(ScenarioAims.destinations(mengsk).stream().noneMatch(crystals::contains));
        crystals.forEach(p -> assertTrue(ScenarioAims.homes(kerrigan).stream().noneMatch(h -> h.planet().equals(p))));
    }

    @Test
    void theZergAttackDylarFour() {
        GameState state = firstPlanning(2, Variant.DESPERATE_ALLIANCE);
        Faction zerg = state.players().values().stream().map(p -> p.faction()).filter(f -> f != Faction.RAYNOR).findFirst().orElseThrow();
        assertEquals(List.of(new PlanetId("dylar_iv")), ScenarioAims.destinations(as(state, zerg)));
        assertEquals(List.of(), ScenarioAims.destinations(as(state, Faction.RAYNOR)));
    }

    @Test
    void theSeekersTimeRunsOutWithThePointsOfTheOthers() {
        GameState state = firstPlanning(4, Variant.QUEST_FOR_URAJ_AND_KHALIS);
        PlayerId mengsk = ScenarioQuery.playerOf(state, Faction.MENGSK).orElseThrow();
        Player p = state.players().get(mengsk);
        Player halfWay = new Player(p.id(), p.faction(), 10, p.workerPool(), p.buildingLevels(), p.moduleCounts(),
                p.combatCardDrawPile(), p.hand(), p.discardPile(), p.technologyDeck(), p.playAreaTechnologies(), p.eliminated(),
                p.resourceTokens(), p.chosenLeadershipCards(), p.leadershipCardsInPlayArea(), p.specialOrderPool(),
                p.armedLeadershipCards(), p.lostComponents());
        GameState half = new GameState(state.flow(), state.rng(), state.ruleset(), state.players().plus(mengsk, halfWay), state.planets(),
                state.routes(), state.units(), state.orders(), state.orderStacks(), state.bases(), state.installations(),
                state.transports(), state.resourceCards(), state.eventCards(), state.eventDeck(), state.guardTokens(),
                state.conquestPointTokens(), state.transportImmunity(), state.scenarioItems());
        Board tassadar = as(half, Faction.TASSADAR);
        assertEquals(0.5, ScenarioAims.timeLeft(tassadar, tassadar.me()));
    }
}
