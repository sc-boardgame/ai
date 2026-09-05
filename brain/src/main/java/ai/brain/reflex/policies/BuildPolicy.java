package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.UnitDef;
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
 * strength and targeting coverage into the safest area ({@code BLD-BG-110}), then a building before
 * a module ({@code BLD-BG-150}), then a base where our units stand ({@code BLD-BG-120}). Every loop
 * is bounded by the engine (unit build limit, one upgrade each, one base) or by a worker target that
 * each purchase moves toward.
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
            if (ownRoutes.contains(c.route()) || b.unitsOf(b.me(), planet).size() < 2) {
                continue;
            }
            PlanetId other = b.routePlanets(c.route()).stream().filter(p -> !p.equals(planet)).findFirst().orElse(planet);
            // A road is worth building toward conquest points we do not hold, or an enemy we can reach;
            // a second road from the same planet only when the first one leads somewhere worse.
            double worth = HeuristicOrderPlannerBridge.unclaimedOrContestedValue(b, other);
            if (worth < 8 && ownRoutes.isEmpty()) {
                worth = Math.max(worth, b.planetValue(other) * 0.5);
            }
            if (worth < 4) {
                continue;
            }
            double score = 2 + worth * 0.3 - (b.hasEnemyBaseOn(other) ? 1 : 0) - ownRoutes.size() * 2;
            candidates.add(new Candidate(c, score));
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

    private Optional<Decision> upgrades(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PurchaseBuildingOrModule c : s.offered(Command.PurchaseBuildingOrModule.class)) {
            double score = switch (c.upgrade()) {
                case Command.PurchaseBuildingOrModule.Upgrade.Building building -> 6;
                case Command.PurchaseBuildingOrModule.Upgrade.Module module -> switch (module.id().type()) {
                    case SUPPLY -> 4;
                    case RESEARCH_AND_DEVELOPMENT -> 3;
                    case AIR_SUPPORT -> 2.5;
                    case DEFENSIVE, ASSIST, OFFENSIVE -> 2;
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
