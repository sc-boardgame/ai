package ai.brain.plan;

import ai.brain.board.Board;
import ai.brain.profile.Doctrine;
import ai.brain.reflex.Situation;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.RedactedOrder;
import java.util.ArrayList;
import java.util.List;
import org.pcollections.PVector;

/**
 * The order planner with no playbook: scores every legal placement by its intended use on that
 * planet, the doctrine's order mix, stack effects ({@code PLAN-BG-050}/{@code 080}: a token on top
 * executes first and delays what it covers) and the Build-below-Mobilize expansion pattern
 * (rulebook tip under {@code PLAN-BG-080}).
 */
public final class HeuristicOrderPlanner implements OrderPlanner {

    public static final String NAME = "reflex.orderPlanner";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<RankedPlacement> rank(Situation s, List<Command.PlaceOrder> offered) {
        List<RankedPlacement> out = new ArrayList<>();
        for (Command.PlaceOrder c : offered) {
            out.add(new RankedPlacement(c, score(s.board(), s.memory(), s.profile().doctrine(),
                    s.profile().temperament().attackMargin(), c)));
        }
        return out;
    }

    static double score(Board b, SeatMemory memory, Doctrine doctrine, int attackMargin, Command.PlaceOrder c) {
        PlanetId planet = c.planet();
        PlayerId me = b.me();
        boolean base = b.baseOf(me, planet).isPresent();
        int ownUnits = b.unitsOf(me, planet).size();
        int enemyUnits = b.enemyUnitsOn(planet).size();
        boolean enemyBase = b.hasEnemyBaseOn(planet);
        double score = doctrine.orderMix(c.type()) * 10;

        switch (c.type()) {
            case BUILD -> {
                if (base) {
                    score += 6 + (b.mine().workerPool().available() >= 2 ? 2 : -3);
                } else if (ownUnits > 0 && !enemyBase) {
                    score += 8; // found a base here (BLD-BG-020 sub-step 3, BLD-BG-060)
                } else if (ownUnits > 0) {
                    score += 1;
                } else if (memory.hasOwnOrder(planet, OrderType.MOBILIZE)) {
                    score -= 5; // above our own Mobilize: executes first, before units arrive (PLAN-BG-080)
                } else {
                    score -= 1; // below a Mobilize placed later this round: the expansion play
                }
            }
            case MOBILIZE -> {
                if (ownUnits > 0) {
                    double unclaimed = unclaimedValue(b, planet);
                    score += unclaimed * 0.6;
                    if (enemyUnits > 0 && ownUnits >= enemyUnits + attackMargin) {
                        score += 6;
                    } else if (enemyUnits > 0) {
                        score += 1;
                    } else if (unclaimed == 0 && !canTransportInto(b, planet)) {
                        score -= 3; // nothing to claim, nobody to fight, nothing to bring in
                    }
                } else if (canTransportInto(b, planet)) {
                    score += 4 + (enemyBase ? -2 : b.planetValue(planet) * 0.4);
                    if (memory.hasOwnOrder(planet, OrderType.BUILD) && !base) {
                        score += 5; // Build below, Mobilize on top: arrive, then found (PLAN-BG-080 tip)
                    }
                } else {
                    score -= 8;
                }
            }
            case RESEARCH -> {
                if (base) {
                    score += 4 + (b.mine().hand().size() < 4 ? 2 : 0);
                } else {
                    score -= 8; // executes as an Event-card draw only (RCH-BG-010)
                }
            }
            case STAR -> score += base ? 5 : (ownUnits > 0 ? 3 : -4);
        }

        // Stack effects: placing on top of enemy tokens delays them (PLAN-BG-080); stacking on our
        // own same-type token wastes an order.
        PVector<RedactedOrder> stack = b.view().orderStacks().get(planet);
        if (stack != null) {
            long enemyTokens = stack.stream().filter(o -> !o.owner().equals(me)).count();
            if (score > 0) {
                score += Math.min(enemyTokens, 2) * 1.0;
            }
        }
        for (PlacedOrder own : memory.ownOrdersOn(planet)) {
            if (own.type() == c.type()) {
                score -= (c.type() == OrderType.BUILD && base) ? 1.5 : 4;
            }
        }
        // SPO-BW-035: a gold token the Special Order Pool has no room for cannot be executed at all.
        score += SpecialOrderBudget.placementAdjustment(b, memory, c);
        return score;
    }

    /** Value of areas on {@code planet} nobody holds yet, reachable by moving units there. */
    static double unclaimedValue(Board b, PlanetId planet) {
        double v = 0;
        for (int i = 0; i < b.areaCount(planet); i++) {
            if (b.isEmpty(planet, i)) {
                v += b.areaValue(planet, i);
            }
        }
        return v;
    }

    /** {@code MOB-BG-040}/{@code 070}: units on an adjacent planet and our transport on the route. */
    static boolean canTransportInto(Board b, PlanetId planet) {
        for (engine.state.RouteId route : b.transportRoutesOf(b.me(), planet)) {
            for (PlanetId other : b.routePlanets(route)) {
                if (!other.equals(planet) && !b.unitsOf(b.me(), other).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }
}
