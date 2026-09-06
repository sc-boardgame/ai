package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.command.Command;
import engine.state.Frame;
import engine.state.PlanetId;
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
        movement.addAll(transports.stream().filter(t -> !t.useOffensiveModule()).toList());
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

        // 2. Claim: the empty areas we do not yet hold, best first, one unit each. An area none of
        // our movable units may enter — an AreaDef restriction such as Gehenna Station's flyers-only
        // strategic area, or a full one (MOB-BG-030) — is skipped rather than ending the step: on an
        // expansion the units that never land forfeit the Build waiting below (BLD-BG-120).
        if (stance.claim()) {
            List<Integer> claims = new ArrayList<>();
            for (int a = 0; a < b.areaCount(planet); a++) {
                if (b.isEmpty(planet, a)) {
                    claims.add(a);
                }
            }
            claims.sort(Comparator.comparingInt(a -> -b.areaValue(planet, a)));
            for (int a : claims) {
                Optional<Decision> move = bestMoveInto(s, movement, planet, a, baseArea, garrison);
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
     * The strongest movable unit that can enter {@code dest} without stripping the base area below
     * its garrison; transported units count as free (they leave nothing behind we defend here).
     */
    private static Optional<Decision> bestMoveInto(
            Situation s, List<Command> movement, PlanetId planet, int dest, int baseArea, int garrison) {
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
            double score = b.strength(unit);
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
