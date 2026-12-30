package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.board.ScenarioAims;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.Faction;
import engine.command.Command;
import engine.query.ScenarioQuery;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.Unit;
import engine.state.UnitId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The Move Units step ({@code MOB-BG-030}…{@code 090}) as a reflex: attack the one enemy area we can
 * outnumber by the temperament's margin ({@code MOB-BG-060} allows one battle, {@code MOB-BG-090}
 * gives the attacker +2 over the limit), otherwise claim the empty areas one unit at a time, most
 * valuable first and skipping any our units may not enter ({@code CORE-BG-030}), keep a garrison in
 * the base area, and pass. The plan is recomputed from the current view on every call, so units
 * already moved this order ({@code movedThisOrder}) shrink the remaining work and the loop
 * converges.
 */
public final class MobilizePolicy implements Policy {

    public static final String NAME = "reflex.mobilize";

    /**
     * How the step is played (the tactician's macro-actions, docs/architecture.md §5.4):
     * {@code attackArea} forces the target regardless of the margin, {@code attackAllowed} false
     * forbids any attack, {@code claim} false leaves empty areas alone.
     */
    public record Stance(Optional<Integer> attackArea, boolean attackAllowed, boolean claim) {
        public static final Stance DEFAULT = new Stance(Optional.empty(), true, true);
        public static final Stance HOLD = new Stance(Optional.empty(), false, true);
        public static final Stance STAY = new Stance(Optional.empty(), false, false);

        public static Stance attack(int area) {
            return new Stance(Optional.of(area), true, true);
        }

        @Override
        public String toString() {
            return attackArea.map(a -> "ATTACK(" + a + ")").orElse(attackAllowed ? (claim ? "DEFAULT" : "ATTACK_ONLY") : (claim ? "HOLD" : "STAY"));
        }
    }

    private final Stance stance;

    public MobilizePolicy() {
        this(Stance.DEFAULT);
    }

    public MobilizePolicy(Stance stance) {
        this.stance = stance;
    }

    @Override
    public Optional<Decision> decide(Situation s) {
        if (s.cluster() == ai.brain.router.Cluster.DEFEND_MOVE_UNITS) {
            return s.offered(Command.PassDefendMoveUnits.class).stream().findFirst().map(p -> s.decide(p, NAME));
        }
        Optional<Frame.MobilizeFrame> frame = s.context().frame(Frame.MobilizeFrame.class);
        if (frame.isEmpty()) {
            return Optional.empty();
        }
        Board b = s.board();
        PlanetId planet = frame.get().planet();
        List<Command.MoveUnit> moves = s.offered(Command.MoveUnit.class);
        List<Command.TransportUnit> transports = s.offered(Command.TransportUnit.class);
        List<Command> movement = new ArrayList<>();
        movement.addAll(moves);
        // MOD-BW-140: the transport is lost, so only where Air Support leaves no other way in.
        movement.addAll(transports.stream().filter(t -> t.useOffensiveModule() == b.closedToTransports(planet, t.destAreaIndex())).toList());
        if (ScenarioQuery.isUnplayedOvermind(b.state(), b.me())) {
            return swarm(s, planet, transports);
        }
        Optional<Decision> item = carry(s, planet, movement);
        if (item.isPresent()) {
            return item;
        }
        if (movement.isEmpty()) {
            return pass(s);
        }
        Set<UnitId> movable = new HashSet<>();
        for (Command c : movement) {
            movable.add(unitOf(c));
        }
        int garrison = s.profile().temperament().minGarrison();
        int baseArea = b.baseOf(b.me(), planet).map(base -> base.areaIndex()).orElse(-1);

        // 1. Attack: the enemy area with the best value-to-force ratio we can outnumber.
        int target = -1;
        double targetScore = Double.NEGATIVE_INFINITY;
        int force = movable.size();
        for (int a = 0; a < b.areaCount(planet); a++) {
            if (!stance.attackAllowed()) {
                break;
            }
            int enemies = b.enemyUnitsIn(planet, a).size();
            if (enemies == 0) {
                continue;
            }
            if (stance.attackArea().isPresent() && stance.attackArea().get() != a) {
                continue;
            }
            int already = b.unitsOf(b.me(), planet, a).size();
            if (stance.attackArea().isEmpty() && already + force < enemies + s.profile().temperament().attackMargin()) {
                continue;
            }
            double score = b.areaValue(planet, a) + (b.baseIn(planet, a).isPresent() ? 4 : 0) - enemies;
            if (score > targetScore) {
                targetScore = score;
                target = a;
            }
        }
        if (target >= 0) {
            int limit = b.area(planet, target).unitLimit() + 2;
            int already = b.unitsOf(b.me(), planet, target).size();
            if (already < limit) {
                Optional<Decision> move = bestMoveInto(s, movement, planet, target, baseArea, garrison);
                if (move.isPresent()) {
                    return move;
                }
            }
            if (already > 0) {
                return pass(s); // committed: do not scatter the rest
            }
        }

        // 2. Claim: the empty areas a unit of ours would earn something by standing in
        // (Board.standingWorth — a resource area on a planet where only we have a base pays its
        // card with nobody there, REGR-BG-080, so it is not worth a move), best first, one unit
        // each. An area none of our movable units may enter — an AreaDef restriction such as
        // Gehenna Station's flyers-only strategic area, or a full one (MOB-BG-030) — is skipped
        // rather than ending the step: on an expansion the units that never land forfeit the Build
        // waiting below (BLD-BG-120).
        if (stance.claim()) {
            List<Integer> claims = new ArrayList<>();
            for (int a = 0; a < b.areaCount(planet); a++) {
                if (b.isEmpty(planet, a) && b.standingWorth(planet, a) > 0) {
                    claims.add(a);
                }
            }
            claims.sort(Comparator.comparingInt(a -> -b.standingWorth(planet, a)));
            for (int a : claims) {
                Optional<Decision> fromCard = fromLeadershipCard(s, a);
                if (fromCard.isPresent()) {
                    return fromCard;
                }
                Optional<Decision> move = bestMoveInto(s, movement, planet, a, baseArea, garrison, b.standingWorth(planet, a));
                if (move.isPresent()) {
                    return move;
                }
            }
        }
        // 3. Reinforce our base area when enemies are on the planet and it is thin.
        if (baseArea >= 0 && !b.enemyUnitsOn(planet).isEmpty()
                && b.unitsOf(b.me(), planet, baseArea).size() < b.enemyUnitsOn(planet).size()) {
            Optional<Decision> move = bestMoveInto(s, movement, planet, baseArea, -1, 0);
            if (move.isPresent()) {
                return move;
            }
        }
        return pass(s);
    }

    /**
     * {@code SCEN-BW-570}: the Overmind nobody plays. A unit of his on Dylar IV wins at once, so
     * everybody goes there and to Torus on the way, but the last one on a planet with a base of his
     * ({@code SCEN-BW-580}). Whoever stands where they arrive is gone without a battle, so they go
     * where most of the others stand and never where Jim Raynor does.
     */
    private static Optional<Decision> swarm(Situation s, PlanetId planet, List<Command.TransportUnit> transports) {
        Board b = s.board();
        boolean wins = planet.equals(ScenarioQuery.DYLAR_IV);
        PlayerId raynor = ScenarioQuery.playerOf(b.state(), Faction.RAYNOR).orElseThrow();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.TransportUnit c : transports) {
            PlanetId from = b.state().units().get(c.unit()).inArea().orElseThrow().planet();
            boolean lastGuard = b.baseOf(b.me(), from).isPresent() && b.unitsOf(b.me(), from).size() == 1;
            if (wins || !lastGuard && b.unitsOf(raynor, planet, c.destAreaIndex()).isEmpty()) {
                candidates.add(new Candidate(c, b.strength(c.unit()) + 10 * b.enemyUnitsIn(planet, c.destAreaIndex()).size()));
            }
        }
        return candidates.isEmpty() ? pass(s) : Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    /** {@code SCEN-BW-080}: picks up a crystal that lies where it does not belong, and moves one we carry towards home. */
    private static Optional<Decision> carry(Situation s, PlanetId planet, List<Command> movement) {
        Optional<Command> pickUp = pickUp(s);
        if (pickUp.isPresent()) {
            return pickUp.map(c -> s.decide(c, NAME));
        }
        return movement.stream()
                .filter(c -> ScenarioAims.bringsHome(s.board(), unitOf(c), planet, destOf(c)) > 0)
                .filter(c -> s.board().enemyUnitsIn(planet, destOf(c)).isEmpty())
                .max(Comparator.comparingDouble(c -> ScenarioAims.bringsHome(s.board(), unitOf(c), planet, destOf(c))))
                .map(c -> s.decide(c, NAME));
    }

    /** The item to pick up here, if any, by the unit that can take the most. */
    public static Optional<Command> pickUp(Situation s) {
        return s.offered(Command.PickUpScenarioItem.class).stream()
                .filter(c -> ScenarioAims.wants(s.board(), c.item()))
                .max(Comparator.comparingDouble(c -> s.board().strength(c.unit())))
                .map(Command.class::cast);
    }

    /**
     * Units held on one of our Leadership cards (Raynor's Raiders' Ghosts) that the Mobilize may put
     * into {@code dest} ({@code Command.MoveUnitsFromLeadershipCard}): they leave no area behind, so
     * they are the cheapest claim there is, and before this the policy never looked at them — an
     * arrival whose only board unit held an area worth more than the target passed with three
     * Ghosts waiting on the card.
     */
    private static Optional<Decision> fromLeadershipCard(Situation s, int dest) {
        List<Candidate> candidates = new ArrayList<>();
        for (Command.MoveUnitsFromLeadershipCard c : s.offered(Command.MoveUnitsFromLeadershipCard.class)) {
            if (c.areaIndex() == dest) {
                candidates.add(new Candidate(c, c.units().stream().mapToDouble(u -> s.board().strength(u)).sum()));
            }
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    private static Optional<Decision> bestMoveInto(
            Situation s, List<Command> movement, PlanetId planet, int dest, int baseArea, int garrison) {
        return bestMoveInto(s, movement, planet, dest, baseArea, garrison, Double.POSITIVE_INFINITY);
    }

    /**
     * The strongest movable unit that can enter {@code dest} without stripping the base area below
     * its garrison and without giving up more than {@code destWorth}: a unit that is the last of
     * ours in an area it holds alone ({@code CORE-BG-030}) takes that area's
     * {@link Board#standingWorth} with it when it leaves — a conquest area stops paying ({@code
     * REGR-BG-110}), a resource area next to enemies stops being ours — so it is charged against the
     * move and never moves for an area worth less. Transported units leave nothing behind that we
     * defend <em>here</em>, but the same charge applies to the area they leave.
     */
    private static Optional<Decision> bestMoveInto(
            Situation s, List<Command> movement, PlanetId planet, int dest, int baseArea, int garrison, double destWorth) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command c : movement) {
            if (destOf(c) != dest) {
                continue;
            }
            UnitId unit = unitOf(c);
            Unit u = b.state().units().get(unit);
            if (c instanceof Command.MoveUnit && baseArea >= 0 && b.areaIndexOf(u) == baseArea
                    && b.unitsOf(b.me(), planet, baseArea).size() <= garrison) {
                continue;
            }
            if (ScenarioAims.bringsHome(b, unit, planet, dest) < 0) {
                continue;
            }
            double vacated = vacatedWorth(b, u);
            if (vacated >= destWorth) {
                continue;
            }
            double score = b.strength(unit) - vacated;
            if (c instanceof Command.TransportUnit) {
                score += 0.5;
            }
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    /** What {@code u}'s area stops earning us once it leaves: its standing worth if it holds the area alone. */
    static double vacatedWorth(Board b, Unit u) {
        if (!(u.location() instanceof engine.state.UnitLocation.InArea in)) {
            return 0;
        }
        if (b.unitsOf(b.me(), in.planet(), in.areaIndex()).size() != 1
                || b.baseIn(in.planet(), in.areaIndex()).filter(base -> base.id().owner().equals(b.me())).isPresent()
                || !b.controls(b.me(), in.planet(), in.areaIndex())) {
            return 0;
        }
        return b.standingWorth(in.planet(), in.areaIndex());
    }

    private static UnitId unitOf(Command c) {
        return switch (c) {
            case Command.MoveUnit m -> m.unit();
            case Command.TransportUnit t -> t.unit();
            default -> throw new IllegalArgumentException("not a movement: " + c);
        };
    }

    private static int destOf(Command c) {
        return switch (c) {
            case Command.MoveUnit m -> m.destAreaIndex();
            case Command.TransportUnit t -> t.destAreaIndex();
            default -> throw new IllegalArgumentException("not a movement: " + c);
        };
    }

    private static Optional<Decision> pass(Situation s) {
        return s.offered(Command.PassMobilizeStep.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }
}
