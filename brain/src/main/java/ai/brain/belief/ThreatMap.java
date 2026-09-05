package ai.brain.belief;

import ai.brain.board.Board;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.RouteId;
import engine.state.Unit;
import java.util.HashMap;
import java.util.Map;

/**
 * The belief model's threat map (docs/architecture.md §5.5, §5.12): for every area, the enemy
 * force that could reach it this round — units already on the planet ({@code CORE-BG-040}) plus
 * units on adjacent planets whose owner has a transport on a connecting route ({@code MOB-BG-040},
 * {@code MOB-BG-070}). Force is measured in unit strength (cost-weighted) and in unit count.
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
                if (!engine.query.UnitQuery.controllerOf(u).equals(defender)) {
                    t = t.plus(b.strength(u.id()), 1);
                }
            }
            for (RouteId route : b.state().transports().values().stream()
                    .filter(tr -> !tr.id().owner().equals(defender))
                    .map(tr -> tr.route()).toList()) {
                if (!b.routePlanets(route).contains(planet)) {
                    continue;
                }
                PlayerId carrier = b.state().transports().values().stream()
                        .filter(tr -> tr.route().equals(route)).findFirst().orElseThrow().id().owner();
                for (PlanetId other : b.routePlanets(route)) {
                    if (other.equals(planet)) {
                        continue;
                    }
                    for (Unit u : b.unitsOf(carrier, other)) {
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
