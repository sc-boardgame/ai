package ai.brain.fixtures;

import engine.state.GameState;
import engine.state.Unit;
import engine.state.UnitId;
import org.pcollections.PMap;

/** Positions no bot gets into by itself, made from one that a game did reach. */
public final class Edits {

    private Edits() {
    }

    public static Games.Position withUnit(Games.Position p, Unit unit) {
        return new Games.Position(withUnits(p.state(), p.state().units().plus(unit.id(), unit)), p.memories(), p.commands());
    }

    private static GameState withUnits(GameState s, PMap<UnitId, Unit> units) {
        return new GameState(s.flow(), s.rng(), s.ruleset(), s.players(), s.planets(), s.routes(), units, s.orders(), s.orderStacks(),
                s.bases(), s.installations(), s.transports(), s.resourceCards(), s.eventCards(), s.eventDeck(), s.guardTokens(),
                s.conquestPointTokens(), s.transportImmunity(), s.scenarioItems(), s.forfeited(), s.undoPoints());
    }
}
