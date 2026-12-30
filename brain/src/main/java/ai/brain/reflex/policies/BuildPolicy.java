package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.AreaRestriction;
import engine.catalog.BuildingDef;
import engine.catalog.UnitDef;
import engine.catalog.UnitType;
import engine.command.Command;
import engine.query.ResourcePaymentQuery;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.ResourceCardId;
import engine.state.Unit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Build order's three sub-steps ({@code BLD-BG-020}): workers up to what our Resource cards can
 * employ ({@code RES-BG-050}), a transport where expansion needs one ({@code BLD-BG-090}), units by
 * strength and targeting coverage into the safest area ({@code BLD-BG-110}) — a flyer while a
 * flyers-only area waits for one ({@code UNIT-BW-015}) — then a building before a module ({@code
 * BLD-BG-150}), the building worth the units it newly unlocks ({@code UNIT-BG-040}), then a base
 * where our units stand ({@code BLD-BG-120}). Every loop
 * is bounded by the engine (unit build limit, one upgrade each, one base) or by a worker target that
 * each purchase moves toward. Make Do With Little's free worker or transport (BW10.11, {@code
 * LEAD-BW-050}) is always claimed: a transport where a paid one would have been worth building, a
 * worker otherwise.
 */
public final class BuildPolicy implements Policy {

    public static final String NAME = "reflex.build";

    @Override
    public Optional<Decision> decide(Situation s) {
        Optional<Frame.BuildFrame> frame = s.context().frame(Frame.BuildFrame.class);
        if (frame.isEmpty()) {
            return Optional.empty();
        }
        return switch (frame.get().step()) {
            case UNITS -> units(s, frame.get());
            case UPGRADES -> upgrades(s);
            case BASE -> base(s, frame.get());
        };
    }

    private Optional<Decision> units(Situation s, Frame.BuildFrame frame) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        int workersTarget = workerTarget(b, s.memory().round());
        int workersOwned = b.mine().workerPool().available() + b.mine().workerPool().unavailable()
                + b.mine().workerPool().working().values().stream().mapToInt(Integer::intValue).sum();
        boolean unitsAffordable = !s.offered(Command.BuildUnit.class).isEmpty();
        for (Command.BuildWorkers c : s.offered(Command.BuildWorkers.class)) {
            if (workersOwned < workersTarget) {
                // Units first while the build limit allows; workers fill what is left.
                candidates.add(new Candidate(c, unitsAffordable ? 2.5 : 6.0));
            }
        }
        PlanetId planet = frame.planet();
        java.util.List<engine.state.RouteId> ownRoutes = b.transportRoutesOf(b.me(), planet);
        for (Command.BuildTransport c : s.offered(Command.BuildTransport.class)) {
            transportScore(b, planet, ownRoutes, c.route()).ifPresent(score -> candidates.add(new Candidate(c, score)));
        }
        // Make Do With Little: free, so it outranks every paid purchase and is never passed up.
        for (Command.BuildFreeWorker c : s.offered(Command.BuildFreeWorker.class)) {
            candidates.add(new Candidate(c, workersOwned < workersTarget ? FREE_BUILD + 1 : FREE_BUILD - 1));
        }
        for (Command.BuildFreeTransport c : s.offered(Command.BuildFreeTransport.class)) {
            transportScore(b, planet, ownRoutes, c.route())
                    .ifPresent(score -> candidates.add(new Candidate(c, FREE_BUILD + score)));
        }
        boolean haveAntiAir = false;
        boolean haveAntiGround = false;
        for (Unit u : b.unitsOn(planet)) {
            if (u.id().owner().equals(b.me())) {
                UnitDef d = b.def(u.id());
                haveAntiAir |= d.canTargetFlying();
                haveAntiGround |= d.canTargetGround();
            }
        }
        // UNIT-BW-015: a flyers-only area takes flying units and nothing else, so while one on
        // this planet (or on any planet we have a base on) is still ours to take, a flyer is the
        // only unit that can — Hydrax's conquest area and its strategic area both are.
        double flyerBonus = unclaimedFlyerOnlyWorth(b, planet) > 0 ? FLYER_ONLY_HERE
                : unclaimedFlyerOnlyWorthAnywhere(b) > 0 ? FLYER_ONLY_ELSEWHERE : 0;
        for (Command.BuildUnit c : s.offered(Command.BuildUnit.class)) {
            if (!c.destroys().isEmpty()) {
                continue; // never destroy own units to make room
            }
            UnitDef d = b.def(c.unit());
            double score = 2 + b.strength(d);
            if (!haveAntiAir && d.canTargetFlying()) {
                score += 1.5;
            }
            if (!haveAntiGround && d.canTargetGround()) {
                score += 1.5;
            }
            if (d.type() == UnitType.FLYING) {
                score += flyerBonus;
            }
            if (d.assist()) {
                score -= 1;
            }
            score += areaSafety(b, planet, c.areaIndex());
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return pass(s);
        }
        return Optional.of(recomposed(s, s.choose(candidates, s.profile().temperature().tactical(), NAME)));
    }

    /** Above any paid purchase's score: a free build costs nothing. */
    private static final double FREE_BUILD = 20;

    /** A transport's worth on {@code route} out of {@code planet}, or empty where it is not worth building. */
    private static Optional<Double> transportScore(Board b, PlanetId planet, List<engine.state.RouteId> ownRoutes,
                                                   engine.state.RouteId route) {
        if (ownRoutes.contains(route) || b.unitsOf(b.me(), planet).size() < 2) {
            return Optional.empty();
        }
        PlanetId other = b.routePlanets(route).stream().filter(p -> !p.equals(planet)).findFirst().orElse(planet);
        // A road is worth building toward conquest points we do not hold, or an enemy we can reach;
        // a second road from the same planet only when the first one leads somewhere worse.
        double worth = HeuristicOrderPlannerBridge.unclaimedOrContestedValue(b, other);
        if (worth < 8 && ownRoutes.isEmpty()) {
            worth = Math.max(worth, b.planetValue(other) * 0.5);
        }
        if (worth < 4) {
            return Optional.empty();
        }
        return Optional.of(2 + worth * 0.3 - (b.hasEnemyBaseOn(other) ? 1 : 0) - ownRoutes.size() * 2);
    }

    /** Prefer the base area, then areas with fewer own units and no enemies. */
    private static double areaSafety(Board b, PlanetId planet, int areaIndex) {
        double score = b.baseIn(planet, areaIndex).filter(base -> base.id().owner().equals(b.me())).isPresent() ? 1.0 : 0.0;
        score -= b.enemyUnitsIn(planet, areaIndex).size() * 2;
        score -= b.unitsOf(b.me(), planet, areaIndex).size() * 0.2;
        score += b.isEmpty(planet, areaIndex) ? b.areaValue(planet, areaIndex) * 0.2 : 0;
        return score;
    }

    /**
     * {@code RES-BG-050}: more workers than our Resource cards can employ are dead weight, and
     * early rounds want units on the board more than a full worker pool.
     */
    static int workerTarget(Board b, int round) {
        int capacity = 0;
        for (ResourceCardId card : ResourcePaymentQuery.availableResourceCards(b.state(), b.catalog(), b.me())) {
            capacity += ResourcePaymentQuery.capacityOf(b.state(), b.catalog(), card).orElse(0);
        }
        return Math.min(Math.min(capacity, 16), 7 + 2 * Math.max(0, round));
    }

    /** Added to a flying unit while this planet has a flyers-only area we do not hold. */
    static final double FLYER_ONLY_HERE = 2.5;
    /** Added to a flying unit while a planet we have a base on has one. */
    static final double FLYER_ONLY_ELSEWHERE = 1.0;
    /** A building's floor, level with the Supply module and above every other. */
    static final double BUILDING_BASE = 4;
    /** Per newly unlocked flying unit while a flyers-only area on a base planet of ours is unheld. */
    static final double UNLOCKS_FLYER_FOR_AREA = 3;

    /** {@code UNIT-BW-015}: the worth of {@code planet}'s flyers-only areas that are not ours. */
    static int unclaimedFlyerOnlyWorth(Board b, PlanetId planet) {
        int worth = 0;
        for (int a = 0; a < b.areaCount(planet); a++) {
            if (b.area(planet, a).restriction() == AreaRestriction.FLYING_ONLY && !b.controls(b.me(), planet, a)) {
                worth += b.areaValue(planet, a);
            }
        }
        return worth;
    }

    /** The same over every planet we have a base on. */
    static int unclaimedFlyerOnlyWorthAnywhere(Board b) {
        int worth = 0;
        for (engine.state.Base base : b.basesOf(b.me())) {
            worth += unclaimedFlyerOnlyWorth(b, base.planet());
        }
        return worth;
    }

    /**
     * A building is worth the units it lets us build that we cannot build yet ({@code
     * UNIT-BG-040}; a higher level keeps the lower level's units, {@code BLG-BG-050}): their
     * strength, a flyer while a flyers-only area on a base planet of ours waits for one ({@code
     * UNIT-BW-015}), anti-air when the enemy flies and nothing of ours can shoot up, ground attack
     * when nothing of ours can shoot down. A level that unlocks nothing new is worth its floor.
     */
    static double buildingValue(Board b, BuildingDef def) {
        boolean enemyFlyers = false;
        boolean haveAntiAir = false;
        boolean haveAntiGround = false;
        for (Unit u : b.state().units().values()) {
            if (u.location() instanceof engine.state.UnitLocation.InArea) {
                UnitDef d = b.def(u.id());
                if (engine.query.UnitQuery.controllerOf(u).equals(b.me())) {
                    haveAntiAir |= d.canTargetFlying();
                    haveAntiGround |= d.canTargetGround();
                } else {
                    enemyFlyers |= d.type() == UnitType.FLYING;
                }
            }
        }
        boolean flyerOnlyWaiting = unclaimedFlyerOnlyWorthAnywhere(b) > 0;
        double score = BUILDING_BASE;
        for (engine.catalog.UnitDefId type : def.unlocksUnits()) {
            if (b.canBuildUnitType(b.me(), type)) {
                continue;
            }
            UnitDef u = b.def(type);
            score += 0.5 * b.strength(u);
            if (u.type() == UnitType.FLYING && flyerOnlyWaiting) {
                score += UNLOCKS_FLYER_FOR_AREA;
            }
            if (u.canTargetFlying() && enemyFlyers && !haveAntiAir) {
                score += 2;
            }
            if (u.canTargetGround() && !haveAntiGround) {
                score += 1;
            }
        }
        return score;
    }

    /** Above every other module and an ordinary building: without it no transport of ours gets to that base. */
    static final double OFFENSIVE_NEEDED = 6;

    /** {@code MOD-BG-060}, {@code MOD-BW-140}: whether an enemy base next to one of our planets is closed to our transports. */
    static boolean closedBaseInReach(Board b) {
        return b.state().bases().values().stream().filter(base -> b.closedToTransports(base.planet(), base.areaIndex()))
                .anyMatch(base -> b.adjacent(base.planet()).stream().anyMatch(p -> b.hasPresence(b.me(), p)));
    }

    /** {@code MOD-BG-060}: whether an enemy could transport units onto one of our bases this round. */
    private static boolean enemiesCanLand(Board b) {
        return b.basesOf(b.me()).stream().anyMatch(base -> b.opponents().stream().anyMatch(enemy ->
                b.transportRoutesOf(enemy, base.planet()).stream().flatMap(r -> b.routePlanets(r).stream())
                        .anyMatch(p -> !p.equals(base.planet()) && !b.unitsOf(enemy, p).isEmpty())));
    }

    private Optional<Decision> upgrades(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PurchaseBuildingOrModule c : s.offered(Command.PurchaseBuildingOrModule.class)) {
            double score = switch (c.upgrade()) {
                case Command.PurchaseBuildingOrModule.Upgrade.Building building ->
                        buildingValue(b, b.catalog().buildings().get(building.id()));
                case Command.PurchaseBuildingOrModule.Upgrade.Module module -> switch (module.id().type()) {
                    case SUPPLY -> 4;
                    case RESEARCH_AND_DEVELOPMENT -> 3;
                    case AIR_SUPPORT -> enemiesCanLand(b) ? 3.5 : 2.5;
                    case OFFENSIVE -> closedBaseInReach(b) ? OFFENSIVE_NEEDED : 1;
                    case DEFENSIVE, ASSIST -> 2;
                };
            };
            if (c.useSpecialDiscount()) {
                score += 0.5;
            }
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return pass(s);
        }
        return Optional.of(recomposed(s, s.choose(candidates, s.profile().temperature().tactical(), NAME)));
    }

    private Optional<Decision> base(Situation s, Frame.BuildFrame frame) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.BuildBase c : s.offered(Command.BuildBase.class)) {
            double score = 10 + b.areaValue(frame.planet(), c.areaIndex())
                    + b.unitsOf(b.me(), frame.planet(), c.areaIndex()).size()
                    + b.area(frame.planet(), c.areaIndex()).unitLimit();
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return pass(s);
        }
        return Optional.of(recomposed(s, s.choose(candidates, s.profile().temperature().tactical(), NAME)));
    }

    /** Value of {@code planet}'s areas we do not control yet — the reason to open a road there. */
    static final class HeuristicOrderPlannerBridge {
        private HeuristicOrderPlannerBridge() {
        }

        static double unclaimedOrContestedValue(Board b, PlanetId planet) {
            double v = 0;
            for (int a = 0; a < b.areaCount(planet); a++) {
                if (!b.controls(b.me(), planet, a)) {
                    v += b.areaValue(planet, a);
                }
            }
            return v;
        }
    }

    private static Optional<Decision> pass(Situation s) {
        return s.offered(Command.PassBuildStep.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }

    /** docs/architecture.md §6.1: the engine's canonical payment is replaced by the planner's composition. */
    private static Decision recomposed(Situation s, Decision d) {
        engine.command.Command c = ai.brain.reflex.PaymentPlanner.recompose(s.board(), d.command());
        return c.equals(d.command()) ? d : new Decision(c, d.cluster(), d.provider(), d.candidates(), d.playInstance());
    }
}
