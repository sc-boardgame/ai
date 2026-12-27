package ai.brain.belief;

import ai.brain.board.Board;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.RouteId;
import engine.state.Unit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The belief model's threat map (docs/architecture.md §5.5, §5.12): for every area, the enemy
 * force that could reach it this round — units already on the planet ({@code CORE-BG-040}) plus
 * units on adjacent planets whose owner has a transport on a connecting route ({@code MOB-BG-040},
 * {@code MOB-BG-070}), plus units held on a Leadership card (Raynor's Ghosts), which land with any
 * Mobilize of their owner. Force is measured in unit strength (cost-weighted) and in unit count.
 * Computed from the redacted view only; face-down tokens are not read.
 */
public final class ThreatMap {

    public record Threat(double strength, int units) {
        public static final Threat NONE = new Threat(0, 0);

        Threat plus(double s, int n) {
            return new Threat(strength + s, units + n);
        }
    }

    private final Map<PlanetId, Threat> byPlanet;

    private ThreatMap(Map<PlanetId, Threat> byPlanet) {
        this.byPlanet = byPlanet;
    }

    /** Threat to {@code defender} on every placed planet. */
    public static ThreatMap forPlayer(Board b, PlayerId defender) {
        Map<PlanetId, Threat> map = new HashMap<>();
        for (PlanetId planet : b.placedPlanets()) {
            Threat t = Threat.NONE;
            for (Unit u : b.unitsOn(planet)) {
                if (!b.onOneTeam(engine.query.UnitQuery.controllerOf(u), defender)) {
                    t = t.plus(b.strength(u.id()), 1);
                }
            }
            for (PlayerId enemy : b.state().players().keySet()) {
                if (b.onOneTeam(enemy, defender)) {
                    continue;
                }
                // Each neighbour once, however many transports of his lead here.
                Set<PlanetId> from = new HashSet<>();
                for (RouteId route : b.transportRoutesOf(enemy, planet)) {
                    from.addAll(b.routePlanets(route));
                }
                from.remove(planet);
                for (PlanetId other : from) {
                    for (Unit u : b.unitsOf(enemy, other)) {
                        t = t.plus(b.strength(u.id()), 1);
                    }
                }
                if (b.mayPlaceOrder(enemy, planet)) {
                    for (Unit u : b.heldOnLeadershipCards(enemy)) {
                        t = t.plus(b.strength(u.id()), 1);
                    }
                }
            }
            map.put(planet, t);
        }
        return new ThreatMap(map);
    }

    /** Enemy force able to reach any area of {@code planet} this round. */
    public Threat at(PlanetId planet) {
        return byPlanet.getOrDefault(planet, Threat.NONE);
    }
}
