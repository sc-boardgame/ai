package ai.brain.fixtures;

import engine.catalog.CardDef;
import engine.catalog.CatalogFixtures;
import engine.catalog.Faction;
import engine.catalog.Stage;
import engine.catalog.UnitDefId;
import engine.state.CardId;
import engine.state.Flow;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.LeadershipCardId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.pcollections.PMap;

/** Positions no bot gets into by itself, made from one that a game did reach. */
public final class Edits {

    private Edits() {
    }

    public static Games.Position withUnit(Games.Position p, Unit unit) {
        return new Games.Position(with(p.state(), p.state().players(), p.state().units().plus(unit.id(), unit)), p.memories(), p.commands());
    }

    /** With the technology of this name in {@code player}'s play area, whatever his faction. */
    public static Games.Position withTechnologyInPlay(Games.Position p, PlayerId player, String techName) {
        CardId card = Games.CATALOG.cards().entrySet().stream().filter(e -> e.getValue() instanceof CardDef.TechnologyCard t
                && t.techName().equals(techName)).map(Map.Entry::getKey).findFirst().orElseThrow();
        GameState s = p.state();
        Player o = s.players().get(player);
        Player with = new Player(o.id(), o.faction(), o.conquestPoints(), o.workerPool(), o.buildingLevels(), o.moduleCounts(),
                o.combatCardDrawPile(), o.hand(), o.discardPile(), o.technologyDeck(), o.playAreaTechnologies().plus(card), o.eliminated(),
                o.resourceTokens(), o.chosenLeadershipCards(), o.leadershipCardsInPlayArea(), o.specialOrderPool(), o.armedLeadershipCards(),
                o.lostComponents());
        return new Games.Position(with(s, s.players().plus(player, with), s.units()), p.memories(), p.commands());
    }

    /** One more unit of {@code player}'s in the open battle. */
    public static Games.Position withUnitInBattle(Games.Position p, PlayerId player, UnitDefId type) {
        Frame.BattleFrame f = (Frame.BattleFrame) p.state().flow().stack().get(0);
        int free = IntStream.range(0, 100).filter(i -> !p.state().units().containsKey(new UnitId(player, type, i))).findFirst().orElseThrow();
        return withUnit(p, new Unit(new UnitId(player, type, free), new UnitLocation.InArea(f.planet(), f.areaIndex())));
    }

    /** Zeratul on {@code player}'s side of the open battle, whatever his faction. */
    public static Games.Position withZeratulInBattle(Games.Position p, PlayerId player) {
        Frame.BattleFrame f = (Frame.BattleFrame) p.state().flow().stack().get(0);
        return withUnit(p, new Unit(new UnitId(player, CatalogFixtures.PROTOSS_DARK_TEMPLAR, 0), new UnitLocation.InArea(f.planet(), f.areaIndex()),
                Optional.empty(), Optional.of(new LeadershipCardId(Faction.TASSADAR, Stage.II, 0))));
    }

    /** With this frame on top in place of the one there. */
    public static Games.Position withTopFrame(Games.Position p, Frame frame) {
        GameState s = p.state();
        Flow flow = new Flow(s.flow().round(), s.flow().firstPlayer(), s.flow().turnOrder(), s.flow().stack().with(0, frame));
        return new Games.Position(with(s, flow, s.players(), s.units()), p.memories(), p.commands());
    }

    private static GameState with(GameState s, PMap<PlayerId, Player> players, PMap<UnitId, Unit> units) {
        return with(s, s.flow(), players, units);
    }

    private static GameState with(GameState s, Flow flow, PMap<PlayerId, Player> players, PMap<UnitId, Unit> units) {
        return new GameState(flow, s.rng(), s.ruleset(), players, s.planets(), s.routes(), units, s.orders(), s.orderStacks(),
                s.bases(), s.installations(), s.transports(), s.resourceCards(), s.eventCards(), s.eventDeck(), s.guardTokens(),
                s.conquestPointTokens(), s.transportImmunity(), s.scenarioItems(), s.forfeited(), s.undoPoints());
    }
}
