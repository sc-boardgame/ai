package ai.playbook;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.profile.Temperament;
import ai.brain.seat.SeatMemory;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.RouteId;
import engine.view.RedactedOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.pcollections.PVector;

/**
 * Grounds every play of the {@link Playbook} against a view: evaluates each play's preconditions
 * on each planet and returns the feasible {@link PlayInstance}s with a worth estimate. Reads only
 * the redacted view, the threat map and our own order memory.
 */
public final class PlayFinder {

    private PlayFinder() {
    }

    public static List<PlayInstance> find(Board b, SeatMemory memory, Temperament temperament) {
        List<PlayInstance> out = new ArrayList<>();
        PlayerId me = b.me();
        ThreatMap threats = ThreatMap.forPlayer(b, me);
        for (PlanetId planet : b.placedPlanets()) {
            if (!b.mayPlaceOrder(me, planet)) {
                continue; // PLAN-BG-040
            }
            boolean base = b.baseOf(me, planet).isPresent();
            int own = b.unitsOf(me, planet).size();
            int enemy = b.enemyUnitsOn(planet).size();
            boolean enemyBase = b.hasEnemyBaseOn(planet);
            Optional<PlanetId> source = bestSource(b, planet);
            int transportable = source.map(s -> b.unitsOf(me, s).size()).orElse(0);
            double unclaimed = unclaimedValue(b, planet);

            if (!base && own > 0 && !enemyBase) {
                out.add(new PlayInstance(Playbook.FOUND_BASE, planet, Optional.empty(), 10 + b.planetValue(planet) * 0.3));
            }
            if (!base && own == 0 && !enemyBase && source.isPresent() && transportable >= 2 && enemy == 0) {
                out.add(new PlayInstance(Playbook.EXPAND_FOUND_BASE, planet, source, 8 + b.planetValue(planet) * 0.4));
            }
            if (own > 0 && unclaimed > 0) {
                out.add(new PlayInstance(Playbook.CLAIM_AREAS, planet, Optional.empty(), unclaimed * 0.6));
            }
            if (enemy > 0 && own + transportable >= enemy + temperament.attackMargin()) {
                double worth = 4 + contestedValue(b, planet) * 0.4 + (enemyBase ? 3 : 0) - enemy;
                out.add(new PlayInstance(Playbook.ASSAULT, planet, source, worth));
            }
            ThreatMap.Threat threat = threats.at(planet);
            if (base && threat.units() > 0 && own < threat.units() + 1 && transportable > 0) {
                out.add(new PlayInstance(Playbook.REINFORCE, planet, source, 5 + threat.strength()));
            }
            if (base) {
                double economy = 5 + (b.mine().workerPool().available() >= 2 ? 3 : -2);
                out.add(new PlayInstance(Playbook.ECONOMY_TURN, planet, Optional.empty(), economy));
                double tech = 3 + (b.mine().hand().size() < 5 ? 2 : 0) + (b.mine().workerPool().available() >= 3 ? 1 : 0);
                out.add(new PlayInstance(Playbook.TECH_UP, planet, Optional.empty(), tech));
                PVector<RedactedOrder> stack = b.view().orderStacks().get(planet);
                long enemyTokens = stack == null ? 0 : stack.stream().filter(o -> !o.owner().equals(me)).count();
                if (enemyTokens > 0) {
                    out.add(new PlayInstance(Playbook.BLOCK, planet, Optional.empty(), 3 + enemyTokens * 2));
                }
            }
            // EVACUATE is placed on the refuge: a planet we hold next to an outnumbered force of ours.
            if (own > 0) {
                for (RouteId route : b.transportRoutesOf(me, planet)) {
                    for (PlanetId other : b.routePlanets(route)) {
                        if (other.equals(planet) || b.unitsOf(me, other).isEmpty() || b.baseOf(me, other).isPresent()) {
                            continue;
                        }
                        ThreatMap.Threat t = threats.at(other);
                        if (t.units() > b.unitsOf(me, other).size() + 1) {
                            out.add(new PlayInstance(Playbook.EVACUATE, planet, Optional.of(other), 4 + t.strength()));
                        }
                    }
                }
            }
        }
        return out;
    }

    /** The adjacent planet with the most of our units reachable over our transport ({@code MOB-BG-070}). */
    static Optional<PlanetId> bestSource(Board b, PlanetId target) {
        PlanetId best = null;
        int bestUnits = 0;
        for (RouteId route : b.transportRoutesOf(b.me(), target)) {
            for (PlanetId other : b.routePlanets(route)) {
                if (other.equals(target)) {
                    continue;
                }
                int n = b.unitsOf(b.me(), other).size();
                if (n > bestUnits) {
                    bestUnits = n;
                    best = other;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    static double unclaimedValue(Board b, PlanetId planet) {
        double v = 0;
        for (int a = 0; a < b.areaCount(planet); a++) {
            if (b.isEmpty(planet, a)) {
                v += b.areaValue(planet, a);
            }
        }
        return v;
    }

    static double contestedValue(Board b, PlanetId planet) {
        double v = 0;
        for (int a = 0; a < b.areaCount(planet); a++) {
            if (!b.enemyUnitsIn(planet, a).isEmpty()) {
                v += b.areaValue(planet, a);
            }
        }
        return v;
    }

    /**
     * Whether placing {@code step} now would put it on top of one of our own tokens that the play
     * needs <em>above</em> it ({@code Play.OrderSpec#mustStayBelow}). The last token placed on a
     * planet executes first ({@code PLAN-BG-080}), so an expansion's Build placed over a Mobilize
     * we already put on the target executes before any unit lands and has no base to found
     * ({@code BLD-BG-120}); the play is broken there for this round, not one step from done
     * (ui-browser#88).
     */
    static boolean wouldCoverLaterStep(PlayInstance instance, PlayInstance.Step step, SeatMemory memory) {
        if (step.mustStayBelow() < 0) {
            return false;
        }
        PlayInstance.Step above = instance.steps().get(step.mustStayBelow());
        return memory.hasOwnOrder(above.planet(), above.type());
    }

    /** Whether {@code type} on {@code planet} is one of the instance's outstanding steps. */
    static boolean wants(PlayInstance instance, OrderType type, PlanetId planet) {
        return instance.steps().stream().anyMatch(s -> s.type() == type && s.planet().equals(planet));
    }
}
