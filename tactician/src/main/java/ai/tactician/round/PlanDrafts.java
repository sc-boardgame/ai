package ai.tactician.round;

import ai.api.RoundPlan;
import ai.api.RoundPlan.Buy;
import ai.api.RoundPlan.Move;
import ai.api.RoundPlan.Order;
import ai.api.RoundPlan.OrderKind;
import ai.brain.board.Board;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.AreaRestriction;
import engine.catalog.UnitType;
import engine.state.Base;
import engine.state.PlanetId;
import engine.state.RouteId;
import engine.state.Unit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Round plans written by rule: one per goal the board offers — found a base next door, take an
 * enemy area, hold more of our own planets, build up at home. They are what the seat plays when no
 * strategist answers, and the worked examples the strategist is shown when one does.
 */
public final class PlanDrafts {

    /** A draft with what its trial said about it. */
    public record Tried(RoundPlan plan, List<String> problems, double score) {
    }

    private static final int SAMPLES = 4;
    private static final int LANDING = 3;
    private static final Comparator<Tried> ORDER =
            Comparator.comparingInt((Tried t) -> t.problems().size()).thenComparing(t -> -t.score());

    private PlanDrafts() {
    }

    /** Every draft that rehearses without a fault, best first; faulty ones only when nothing else is left. */
    public static List<Tried> ranked(PlanTrial trial, Board b, SeatInput input, SeatMemory memory) {
        List<Tried> out = new ArrayList<>();
        for (RoundPlan p : drafts(b)) {
            out.add(tried(trial, p, input, memory));
        }
        out.sort(ORDER);
        for (RoundPlan p : out.isEmpty() ? List.<RoundPlan>of() : improvements(b, out.get(0).plan())) {
            out.add(tried(trial, p, input, memory));
        }
        out.sort(ORDER);
        return out;
    }

    private static Tried tried(PlanTrial trial, RoundPlan p, SeatInput input, SeatMemory memory) {
        List<String> problems = trial.rehearse(p, input, memory).problems();
        // A plan with a fault is never played while one without is there, so its score is not worth the time.
        return new Tried(p, problems, problems.isEmpty() ? trial.score(p, input, memory, SAMPLES) : Double.NEGATIVE_INFINITY);
    }

    /** The best draft with one order spent on free ground, on a reserve or a guard where the enemy can land, or its Build on workers first. */
    static List<RoundPlan> improvements(Board b, RoundPlan best) {
        List<RoundPlan> out = new ArrayList<>();
        for (PlanetId target : b.placedPlanets()) {
            Optional<Order> spread = spread(b, target);
            if (spread.isPresent() && best.orders().size() == 4
                    && best.orders().stream().noneMatch(o -> o.type() == OrderKind.MOBILIZE && o.planet().equals(target.name()))) {
                List<Order> orders = new ArrayList<>(best.orders().subList(0, 3));
                orders.add(0, spread.get());
                out.add(new RoundPlan(best.goal() + ", and hold more of " + target.name(), orders, best.notes()));
            }
        }
        for (Base base : b.basesOf(b.me())) {
            if (best.orders().size() < 4 || PlanTrial.enemiesInReach(b, base.planet()) == 0) {
                continue;
            }
            String at = base.planet().name();
            List<Order> firstThree = best.orders().subList(0, 3);
            List<Order> reserve = new ArrayList<>(firstThree);
            reserve.add(new Order(OrderKind.MOBILIZE, at, "Take back whatever he takes here", List.of(), List.of()));
            out.add(new RoundPlan(best.goal() + ", with a reserve on " + at, reserve, best.notes()));
            if (b.broodWar() && b.enemyUnitsIn(base.planet(), base.areaIndex()).isEmpty()) {
                List<Order> guard = new ArrayList<>(firstThree);
                guard.add(new Order(OrderKind.DEFEND, at, "A guard token on the base", List.of(new Move("any", 0, "", RoundPlan.ANY_AREA,
                        base.areaIndex())), List.of()));
                out.add(new RoundPlan(best.goal() + ", with a guard on " + at, guard, best.notes()));
            }
        }
        for (int i = 0; i < best.orders().size(); i++) {
            Order o = best.orders().get(i);
            if (o.type() == OrderKind.BUILD && o.buys().isEmpty()) {
                List<Order> orders = new ArrayList<>(best.orders());
                orders.set(i, new Order(o.type(), o.planet(), "Two more workers, then units", o.moves(), List.of(new Buy("worker", 2, -1, ""))));
                out.add(new RoundPlan(best.goal() + ", with more workers", orders, best.notes()));
                break;
            }
        }
        return out;
    }

    static List<RoundPlan> drafts(Board b) {
        List<RoundPlan> out = new ArrayList<>();
        List<Base> bases = b.basesOf(b.me());
        if (bases.isEmpty()) {
            for (PlanetId p : b.placedPlanets()) {
                if (b.unitsOf(b.me(), p).isEmpty()) {
                    continue;
                }
                foundHere(b, p).ifPresent(o -> out.add(plan("Found a new base on " + p.name(), List.of(o), b, p)));
            }
            return out;
        }
        PlanetId home = bases.stream().map(Base::planet).max(Comparator.comparingInt(b::planetValue)).orElseThrow();
        Order research = new Order(OrderKind.RESEARCH, home.name(), "Combat cards and a technology", List.of(), List.of());
        Order build = new Order(OrderKind.BUILD, home.name(), "Spend the workers at home", List.of(), List.of());

        out.add(plan("Build up at home", List.of(build, research), b, home));
        for (Base base : bases) {
            if (!base.planet().equals(home)) {
                String at = base.planet().name();
                out.add(plan("Build up on " + at, List.of(new Order(OrderKind.BUILD, at, "Units for the base here", List.of(), List.of()),
                        research), b, home));
            }
        }
        for (PlanetId target : b.placedPlanets()) {
            boolean base = b.baseOf(b.me(), target).isPresent();
            if (!base && !b.unitsOf(b.me(), target).isEmpty()) {
                foundHere(b, target).ifPresent(o -> {
                    out.add(plan("Found a base on " + target.name() + " with the units already there", List.of(o), b, home));
                    reinforcedFounding(b, target, o).ifPresent(m ->
                            out.add(plan("Reinforce " + target.name() + " and found a base there", List.of(m, o), b, home)));
                });
            }
            for (Base from : bases) {
                if (from.planet().equals(target) || !b.adjacent(from.planet()).contains(target)) {
                    continue;
                }
                expand(b, from, target).ifPresent(orders -> {
                    out.add(plan("Found a base on " + target.name(), orders, b, from.planet()));
                    fannedOut(b, from.planet(), target, orders).ifPresent(wide ->
                            out.add(plan("Found a base on " + target.name() + " and hold the areas around it", wide, b, from.planet())));
                });
            }
            for (int a = 0; a < b.areaCount(target); a++) {
                if (!b.enemyUnitsIn(target, a).isEmpty() || b.baseIn(target, a).filter(x -> !x.id().owner().equals(b.me())).isPresent()) {
                    int area = a;
                    attack(b, target, a).ifPresent(m -> {
                        String goal = "Take area " + area + " of " + target.name();
                        out.add(plan(goal, List.of(m), b, home));
                        out.add(plan(goal + " with fresh Combat cards", List.of(research, m), b, home));
                    });
                }
            }
            spread(b, target).ifPresent(m -> out.add(plan("Hold more of " + target.name(), List.of(m), b, home)));
        }
        return out;
    }

    /** Fills the round up to four orders with work at home: a Build and a Research first, then one more Build. */
    private static RoundPlan plan(String goal, List<Order> core, Board b, PlanetId home) {
        List<Order> orders = new ArrayList<>(core);
        boolean hasBase = b.baseOf(b.me(), home).isPresent();
        String at = home.name();
        Order[] filler = {
                new Order(OrderKind.BUILD, at, "Spend the workers left at home", List.of(), List.of()),
                new Order(OrderKind.RESEARCH, at, "Combat cards and a technology", List.of(), List.of()),
                new Order(OrderKind.RESEARCH, at, "More Combat cards", List.of(), List.of()),
                new Order(OrderKind.BUILD, at, "Spend what is left", List.of(), List.of())};
        for (Order f : filler) {
            if (orders.size() < 4 && hasBase && (orders.stream().noneMatch(o -> o.type() == f.type() && o.planet().equals(at))
                    || f == filler[2] || f == filler[3])) {
                orders.add(f);
            }
        }
        return new RoundPlan(goal, orders, "");
    }

    private static Optional<Order> foundHere(Board b, PlanetId planet) {
        int area = -1;
        double best = Double.NEGATIVE_INFINITY;
        for (int a = 0; a < b.areaCount(planet); a++) {
            int own = b.unitsOf(b.me(), planet, a).size();
            if (own == 0 || !b.enemyUnitsIn(planet, a).isEmpty() || b.baseIn(planet, a).isPresent()) {
                continue;
            }
            double v = own * 2 + b.areaValue(planet, a);
            if (v > best) {
                best = v;
                area = a;
            }
        }
        return area < 0 ? Optional.empty() : Optional.of(new Order(OrderKind.BUILD, planet.name(), "Found the base", List.of(),
                List.of(new Buy("base", 1, area, ""))));
    }

    private static Optional<Order> reinforcedFounding(Board b, PlanetId target, Order found) {
        int area = found.buys().get(0).area();
        return landing(b, target, area, LANDING - b.unitsOf(b.me(), target, area).size());
    }

    /** Transport if there is none, then the landing together in one area, then the base on top of it. */
    private static Optional<List<Order>> expand(Board b, Base from, PlanetId target) {
        if (b.baseOf(b.me(), target).isPresent()) {
            return Optional.empty();
        }
        int area = landingArea(b, target);
        if (area < 0) {
            return Optional.empty();
        }
        boolean road = b.transportRoutesOf(b.me(), target).stream().anyMatch(r -> b.routePlanets(r).contains(from.planet()));
        List<Move> moves = spare(b, from.planet(), target, area, LANDING);
        if (moves.isEmpty()) {
            return Optional.empty();
        }
        List<Order> orders = new ArrayList<>();
        if (!road) {
            orders.add(new Order(OrderKind.BUILD, from.planet().name(), "The transport to " + target.name() + " first", List.of(),
                    List.of(new Buy("transport", 1, -1, target.name()))));
        }
        orders.add(new Order(OrderKind.MOBILIZE, target.name(), "Land together where the base will stand", moves, List.of()));
        orders.add(new Order(OrderKind.BUILD, target.name(), "Found the base", List.of(), List.of(new Buy("base", 1, area, ""))));
        return Optional.of(orders);
    }

    /**
     * The same expansion with one unit under the base and the others one each on the areas around it
     * that will pay: a base brings in only the resources of areas we stand in (REGR-BG-070).
     */
    private static Optional<List<Order>> fannedOut(Board b, PlanetId from, PlanetId target, List<Order> orders) {
        int landing = orders.size() - 2;
        int base = orders.get(landing).moves().get(0).toArea();
        List<Integer> around = new ArrayList<>(IntStream.range(0, b.areaCount(target))
                .filter(a -> a != base && b.isEmpty(target, a) && b.standingWorth(target, a) > 0).boxed().toList());
        around.sort(Comparator.comparingDouble(a -> -b.standingWorth(target, a)));
        List<Move> moves = new ArrayList<>();
        boolean guarded = false;
        for (Move m : orders.get(landing).moves()) {
            for (int i = 0; i < m.count(); i++) {
                Optional<Unit> unit = b.unitsOf(b.me(), from, m.fromArea()).stream().filter(u -> u.id().type().key().equals(m.unit())).findFirst();
                Optional<Integer> area = !guarded ? Optional.empty()
                        : around.stream().filter(a -> unit.isPresent() && mayEnter(b, unit.get(), target, a)).findFirst();
                area.ifPresent(around::remove);
                moves.add(new Move(m.unit(), 1, m.from(), m.fromArea(), area.orElse(base)));
                guarded = true;
            }
        }
        if (moves.stream().allMatch(m -> m.toArea() == base)) {
            return Optional.empty();
        }
        List<Order> out = new ArrayList<>(orders);
        out.set(landing, new Order(OrderKind.MOBILIZE, target.name(), "One unit where the base will stand, one on each area that will pay",
                moves, List.of()));
        return Optional.of(out);
    }

    /** The enemy-free area a base would stand in: room for guards first, then what the area is worth. */
    private static int landingArea(Board b, PlanetId target) {
        int best = -1;
        double bestValue = Double.NEGATIVE_INFINITY;
        for (int a = 0; a < b.areaCount(target); a++) {
            if (!b.enemyUnitsIn(target, a).isEmpty() || b.baseIn(target, a).isPresent()
                    || b.area(target, a).restriction() == AreaRestriction.FLYING_ONLY) {
                continue;
            }
            double v = b.area(target, a).unitLimit() * 2 + b.areaValue(target, a) * 0.5 + b.unitsOf(b.me(), target, a).size() * 3;
            if (v > bestValue) {
                bestValue = v;
                best = a;
            }
        }
        return best;
    }

    private static Optional<Order> landing(Board b, PlanetId target, int area, int count) {
        if (count <= 0) {
            return Optional.empty();
        }
        List<Move> moves = new ArrayList<>();
        for (RouteId r : b.transportRoutesOf(b.me(), target)) {
            for (PlanetId other : b.routePlanets(r)) {
                if (!other.equals(target) && moves.isEmpty()) {
                    moves.addAll(spare(b, other, target, area, count));
                }
            }
        }
        return moves.isEmpty() ? Optional.empty()
                : Optional.of(new Order(OrderKind.MOBILIZE, target.name(), "Reinforce", moves, List.of()));
    }

    /** Up to {@code count} units {@code from} can miss: the base keeps a guard, two when the enemy can reach it. */
    private static List<Move> spare(Board b, PlanetId from, PlanetId target, int area, int count) {
        int keep = b.baseOf(b.me(), from).isEmpty() ? 0 : PlanTrial.enemiesInReach(b, from) > 0 ? 2 : 1;
        int baseArea = b.baseOf(b.me(), from).map(Base::areaIndex).orElse(-1);
        List<Unit> units = new ArrayList<>(b.unitsOf(b.me(), from));
        units.removeIf(u -> !mayEnter(b, u, target, area));
        // Units outside the base area go first, and the strongest of them.
        units.sort(Comparator.comparing((Unit u) -> b.areaIndexOf(u) == baseArea).thenComparing(u -> -b.strength(u.id())));
        int atBase = baseArea < 0 ? 0 : b.unitsOf(b.me(), from, baseArea).size();
        int room = b.area(target, area).unitLimit() - b.unitsOf(b.me(), target, area).size() + (b.enemyUnitsIn(target, area).isEmpty() ? 0 : 2);
        List<Unit> chosen = new ArrayList<>();
        for (Unit u : units) {
            if (chosen.size() >= Math.min(count, room)) {
                break;
            }
            if (b.areaIndexOf(u) == baseArea) {
                if (atBase <= keep) {
                    continue;
                }
                atBase--;
            }
            chosen.add(u);
        }
        return moves(b, chosen, from, area);
    }

    private static List<Move> moves(Board b, List<Unit> units, PlanetId from, int area) {
        Map<String, Integer> grouped = new LinkedHashMap<>();
        for (Unit u : units) {
            grouped.merge(u.id().type().key() + "@" + b.areaIndexOf(u), 1, Integer::sum);
        }
        List<Move> out = new ArrayList<>();
        grouped.forEach((k, n) -> out.add(new Move(k.substring(0, k.indexOf('@')), n, from.name(),
                Integer.parseInt(k.substring(k.indexOf('@') + 1)), area)));
        return out;
    }

    private static boolean mayEnter(Board b, Unit u, PlanetId planet, int area) {
        boolean flying = b.def(u.id()).type() == UnitType.FLYING;
        return switch (b.area(planet, area).restriction()) {
            case FLYING_ONLY -> flying;
            case GROUND_ONLY -> !flying;
            default -> true;
        };
    }

    /** Everything in reach that can be spared, when that is more than what stands there. */
    private static Optional<Order> attack(Board b, PlanetId target, int area) {
        int room = b.area(target, area).unitLimit() + 2;
        List<Move> moves = new ArrayList<>(spare(b, target, target, area, room));
        int count = moves.stream().mapToInt(Move::count).sum();
        for (RouteId r : b.transportRoutesOf(b.me(), target)) {
            for (PlanetId other : b.routePlanets(r)) {
                if (!other.equals(target) && count < room) {
                    List<Move> more = spare(b, other, target, area, room - count);
                    moves.addAll(more);
                    count += more.stream().mapToInt(Move::count).sum();
                }
            }
        }
        if (count == 0 || count <= b.enemyUnitsIn(target, area).size()) {
            return Optional.empty();
        }
        return Optional.of(new Order(OrderKind.MOBILIZE, target.name(), "Attack area " + area + " with everything that can be spared",
                moves, List.of()));
    }

    /** One unit that can be spared, here or one transport away, into each empty area that pays for standing in it. */
    private static Optional<Order> spread(Board b, PlanetId planet) {
        List<PlanetId> sources = new ArrayList<>(List.of(planet));
        for (RouteId r : b.transportRoutesOf(b.me(), planet)) {
            b.routePlanets(r).stream().filter(p -> !sources.contains(p)).forEach(sources::add);
        }
        List<Stack> stacks = new ArrayList<>();
        for (PlanetId from : sources) {
            int baseArea = b.baseOf(b.me(), from).map(Base::areaIndex).orElse(-1);
            for (int a = 0; a < b.areaCount(from); a++) {
                int keep = a != baseArea ? (pays(b, from, a) ? 1 : 0) : PlanTrial.enemiesInReach(b, from) > 0 ? 2 : 1;
                stacks.add(new Stack(from, new ArrayList<>(b.unitsOf(b.me(), from, a)), keep));
            }
        }
        List<Move> moves = new ArrayList<>();
        for (int a = 0; a < b.areaCount(planet); a++) {
            if (!b.isEmpty(planet, a) || !pays(b, planet, a)) {
                continue;
            }
            int area = a;
            for (Stack stack : stacks) {
                Optional<Unit> u = stack.units().size() <= stack.keep() ? Optional.empty()
                        : stack.units().stream().filter(x -> mayEnter(b, x, planet, area)).findFirst();
                if (u.isPresent()) {
                    moves.addAll(moves(b, List.of(u.get()), stack.planet(), a));
                    stack.units().remove(u.get());
                    break;
                }
            }
        }
        return moves.isEmpty() ? Optional.empty()
                : Optional.of(new Order(OrderKind.MOBILIZE, planet.name(), "One unit into each empty area that pays", moves, List.of()));
    }

    /**
     * Whether a unit standing there earns anything by the round's end. A resource area does only on
     * a planet with a base of ours (REGR-BG-040, REGR-BG-070): elsewhere it is ground, not income.
     */
    private static boolean pays(Board b, PlanetId planet, int area) {
        return b.standingWorth(planet, area) > 0 && (b.baseOf(b.me(), planet).isPresent()
                || b.area(planet, area).conquestPoints() > 0 || b.broodWar() && b.area(planet, area).strategic());
    }

    /** Our units in one area, and how many of them stay. */
    private record Stack(PlanetId planet, List<Unit> units, int keep) {
    }
}
