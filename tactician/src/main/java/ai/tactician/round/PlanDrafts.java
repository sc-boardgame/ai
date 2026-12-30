package ai.tactician.round;

import ai.api.RoundPlan;
import ai.api.RoundPlan.Buy;
import ai.api.RoundPlan.Move;
import ai.api.RoundPlan.Order;
import ai.api.RoundPlan.OrderKind;
import ai.brain.board.Board;
import ai.brain.board.ScenarioAims;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.AreaRestriction;
import engine.catalog.UnitType;
import engine.query.ScenarioQuery;
import engine.state.Base;
import engine.state.PlanetId;
import engine.state.RouteId;
import engine.state.Unit;
import engine.state.UnitLocation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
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

    private static final int FIRST_LOOK = 3;
    private static final int SAMPLES = 5;
    private static final int CLOSER_LOOK = 8;
    private static final int PARTNERS = 4;
    private static final int LANDING = 3;
    private static final Comparator<Tried> ORDER =
            Comparator.comparingInt((Tried t) -> t.problems().size()).thenComparing(t -> -t.score())
                    // Alike in every deal: then rather a reserve than a second Build with nothing left to spend.
                    .thenComparing(t -> t.plan().orders().stream().noneMatch(o -> o.type() == OrderKind.MOBILIZE && o.moves().isEmpty()));

    private PlanDrafts() {
    }

    /** Every draft that rehearses without a fault, best first; faulty ones only when nothing else is left. */
    public static List<Tried> ranked(PlanTrial trial, Board b, SeatInput input, SeatMemory memory) {
        List<Tried> out = new ArrayList<>();
        List<RoundPlan> drafts = drafts(b);
        // A quick look at each and a closer one at the best. The map of a scenario offers dozens: one deal each has to do there.
        int first = drafts.size() > CLOSER_LOOK * 3 ? 1 : FIRST_LOOK;
        for (RoundPlan p : drafts) {
            out.add(tried(trial, p, input, memory, first));
        }
        out.sort(ORDER);
        if (out.size() > CLOSER_LOOK) {
            out.subList(CLOSER_LOOK, out.size()).clear();
        }
        out.replaceAll(t -> t.problems().isEmpty() ? new Tried(t.plan(), t.problems(), trial.score(t.plan(), input, memory, SAMPLES)) : t);
        out.sort(ORDER);
        List<RoundPlan> more = new ArrayList<>();
        if (!out.isEmpty()) {
            more.addAll(improvements(b, out.get(0).plan()));
            out.stream().skip(1).limit(PARTNERS).filter(t -> t.problems().isEmpty())
                    .forEach(t -> together(b, out.get(0).plan(), t.plan()).ifPresent(more::add));
        }
        for (RoundPlan p : more) {
            out.add(tried(trial, p, input, memory, SAMPLES));
        }
        out.sort(ORDER);
        return out;
    }

    private static Tried tried(PlanTrial trial, RoundPlan p, SeatInput input, SeatMemory memory, int samples) {
        List<String> problems = trial.rehearse(p, input, memory).problems();
        // A plan with a fault is never played while one without is there, so its score is not worth the time.
        return new Tried(p, problems, problems.isEmpty() ? trial.score(p, input, memory, samples) : Double.NEGATIVE_INFINITY);
    }

    /** The best draft with one order spent on free ground, on a reserve or a guard where the enemy can land, or its Build on workers first. */
    static List<RoundPlan> improvements(Board b, RoundPlan best) {
        List<RoundPlan> out = new ArrayList<>();
        int all = b.ordersPerRound();
        List<Order> rest = withoutAFiller(best);
        for (PlanetId target : b.placedPlanets()) {
            Optional<Order> spread = spread(b, target);
            if (spread.isPresent() && best.orders().size() == all && !rest.isEmpty()
                    && best.orders().stream().noneMatch(o -> o.type() == OrderKind.MOBILIZE && o.planet().equals(target.name()))) {
                List<Order> orders = new ArrayList<>(rest);
                orders.add(0, spread.get());
                out.add(new RoundPlan(best.goal() + ", and hold more of " + target.name(), orders, best.notes()));
            }
        }
        // The reserve belongs where most of them can come first.
        for (Base base : b.basesOf(b.me()).stream()
                .sorted(Comparator.comparingInt((Base x) -> -PlanTrial.enemiesInReach(b, x.planet()))).toList()) {
            if (best.orders().size() < all || rest.isEmpty() || PlanTrial.enemiesInReach(b, base.planet()) == 0) {
                continue;
            }
            String at = base.planet().name();
            List<Order> reserve = new ArrayList<>(rest);
            reserve.add(new Order(OrderKind.MOBILIZE, at, "Take back whatever he takes here", List.of(), List.of()));
            out.add(new RoundPlan(best.goal() + ", with a reserve on " + at, reserve, best.notes()));
            if (b.broodWar() && b.enemyUnitsIn(base.planet(), base.areaIndex()).isEmpty()) {
                List<Order> guard = new ArrayList<>(rest);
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

    /** The plan's orders but the last one that is only work at home, and none if all are what the plan is about. */
    private static List<Order> withoutAFiller(RoundPlan best) {
        for (int i = best.orders().size() - 1; i >= 0; i--) {
            if (best.orders().get(i).moves().isEmpty() && best.orders().get(i).buys().isEmpty()) {
                List<Order> out = new ArrayList<>(best.orders());
                out.remove(i);
                return out;
            }
        }
        return List.of();
    }

    /** Two plans in one round, where their orders fit in: a conquest area here and one there, or more ({@code SCEN-BW-340}). */
    private static Optional<RoundPlan> together(Board b, RoundPlan one, RoundPlan other) {
        List<Order> core = new ArrayList<>(aimed(one));
        core.addAll(aimed(other));
        if (core.size() > b.ordersPerRound() || b.basesOf(b.me()).isEmpty() || aimed(one).isEmpty() || aimed(other).isEmpty()) {
            return Optional.empty();
        }
        PlanetId home = home(b);
        return Optional.of(plan(one.goal() + "; " + other.goal(), core, b, home));
    }

    /** The orders a plan is about, without the work at home that fills it up. */
    private static List<Order> aimed(RoundPlan p) {
        return p.orders().stream().filter(o -> !o.moves().isEmpty() || !o.buys().isEmpty()).toList();
    }

    /** The base that brings in the most: a rich planet shared with an enemy who holds its areas is no home. */
    private static PlanetId home(Board b) {
        return b.basesOf(b.me()).stream().map(Base::planet).max(Comparator.comparingInt((PlanetId p) -> IntStream.range(0, b.areaCount(p))
                .filter(a -> b.controls(b.me(), p, a) || b.isEmpty(p, a) && !b.hasEnemyBaseOn(p)).map(a -> b.areaValue(p, a)).sum())).orElseThrow();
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
        PlanetId home = home(b);
        Order research = new Order(OrderKind.RESEARCH, home.name(), "Combat cards and a technology", List.of(), List.of());
        Order build = new Order(OrderKind.BUILD, home.name(), "Spend the workers at home", List.of(), List.of());

        BiConsumer<String, List<Order>> offer = (name, core) -> {
            out.add(plan(name, core, b, home));
            late(b, name, core, home).ifPresent(out::add);
        };
        out.add(plan("Build up at home", List.of(build, research), b, home));
        for (Base base : bases) {
            if (!base.planet().equals(home)) {
                String at = base.planet().name();
                out.add(plan("Build up on " + at, List.of(new Order(OrderKind.BUILD, at, "Units for the base here", List.of(), List.of()),
                        research), b, home));
            }
        }
        for (PlanetId target : b.placedPlanets()) {
            if (ScenarioQuery.isOrderForbidden(b.state(), b.me(), target)) {
                continue;
            }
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
                    late(b, "Found a base on " + target.name(), orders, from.planet()).ifPresent(out::add);
                    fannedOut(b, from.planet(), target, orders).ifPresent(wide ->
                            out.add(plan("Found a base on " + target.name() + " and hold the areas around it", wide, b, from.planet())));
                });
            }
            for (int a = 0; a < b.areaCount(target); a++) {
                if (!b.enemyUnitsIn(target, a).isEmpty() || b.baseIn(target, a).filter(x -> !b.friendly(x.id().owner())).isPresent()) {
                    String take = "Take area " + a + " of " + target.name();
                    attack(b, target, a).ifPresent(m -> {
                        offer.accept(take, List.of(m));
                        out.add(plan(take + " with fresh Combat cards", List.of(research, m), b, home));
                    });
                    if (b.closedToTransports(target, a)) {
                        landBeside(b, target, a).ifPresent(orders -> offer.accept(take + " from the area beside it", orders));
                        if (b.broodWar() && !b.hasOffensiveModule()) {
                            Order module = new Order(OrderKind.BUILD, home.name(), "The Offensive module gets us past Air Support", List.of(),
                                    List.of(new Buy("offensive", 1, -1, "")));
                            attackFrom(b, target, a, true).ifPresent(m -> offer.accept(take + " with an Offensive module", List.of(module, m)));
                        }
                    }
                }
            }
            for (int a = 0; a < b.areaCount(target); a++) {
                // One unit there is thrown out again by whoever stands next to it.
                if (b.isEmpty(target, a) && b.paysByItself(target, a) && !b.enemyUnitsOn(target).isEmpty()) {
                    String hold = "Hold area " + a + " of " + target.name() + " in force";
                    attack(b, target, a).ifPresent(m -> offer.accept(hold, List.of(m)));
                }
            }
            spread(b, target).ifPresent(m -> offer.accept("Hold more of " + target.name(), List.of(m)));
        }
        for (PlanetId target : ScenarioAims.destinations(b)) {
            for (PlanetId from : b.placedPlanets()) {
                if (!b.unitsOf(b.me(), from).isEmpty()) {
                    storm(b, from, target, home).forEach(out::add);
                    gather(b, from, target, home).forEach(out::add);
                    towards(b, from, target).ifPresent(orders -> out.add(plan("Move from " + from.name() + " towards " + target.name(), orders, b, home)));
                }
            }
        }
        for (UnitLocation.InArea keep : ScenarioAims.keeps(b, b.me())) {
            hold(b, keep, home).forEach(out::add);
        }
        for (UnitLocation.InArea item : ScenarioAims.inOurHands(b)) {
            String goal = ScenarioQuery.isTrumpCard(b.state()) ? "Bring the Psi Emitter closer to dylar_iv" : "Bring the crystal on " + item.planet().name() + " home";
            bringHome(b, item).ifPresent(orders -> out.add(plan(goal, orders, b, home)));
        }
        return out;
    }

    /**
     * The same plan with the work at home first. Points go to whoever stands in a conquest area when
     * the round ends ({@code REGR-BG-110}), so arriving with the last orders leaves the enemy none to
     * throw us out again. Empty for a plan that takes no such area.
     */
    private static Optional<RoundPlan> late(Board b, String goal, List<Order> core, PlanetId home) {
        boolean points = core.stream().anyMatch(o -> o.moves().stream()
                .anyMatch(m -> b.area(new PlanetId(o.planet()), m.toArea()).conquestPoints() * b.conquestPointValue() > 0));
        List<Order> orders = new ArrayList<>(plan(goal, core, b, home).orders());
        if (!points || orders.size() == core.size()) {
            return Optional.empty();
        }
        java.util.Collections.rotate(orders, -core.size());
        return Optional.of(new RoundPlan(goal + " late in the round", orders, ""));
    }

    /** Fills the round up with work at home: a Build and a Research first, then one more Build; the bases elsewhere where there are more orders. */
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
            if (orders.size() < b.ordersPerRound() && hasBase && (orders.stream().noneMatch(o -> o.type() == f.type() && o.planet().equals(at))
                    || f == filler[2] || f == filler[3])) {
                orders.add(f);
            }
        }
        for (Base base : b.basesOf(b.me())) {
            if (orders.size() < b.ordersPerRound() && orders.stream().noneMatch(o -> o.type() == OrderKind.BUILD && o.planet().equals(base.planet().name()))) {
                orders.add(new Order(OrderKind.BUILD, base.planet().name(), "Units for the base here", List.of(), List.of()));
            }
        }
        while (orders.size() < b.ordersPerRound() && hasBase && b.ordersPerRound() > 4) {
            orders.add(new Order(OrderKind.RESEARCH, at, "More Combat cards", List.of(), List.of()));
        }
        return new RoundPlan(goal, orders, "");
    }

    /** One planet closer to where a scenario is decided, with all that can be spared; the attack on that planet itself is a draft of its own. */
    private static Optional<List<Order>> towards(Board b, PlanetId from, PlanetId target) {
        PlanetId next = nextOnTheWay(b, from, target);
        int area = next.equals(from) || next.equals(target) ? -1 : landingArea(b, next);
        if (area < 0) {
            return Optional.empty();
        }
        return overRoad(b, from, next, spare(b, from, next, area, b.area(next, area).unitLimit()), "One planet closer to " + target.name());
    }

    /**
     * Landing beside the area that decides a scenario and taking it with a second Mobilize in the same
     * round: a base with Air Support cannot be landed on (MOD-BG-060), and the bridge of Dylar IV is
     * the only way in (SCEN-BW-460).
     */
    private static List<RoundPlan> storm(Board b, PlanetId from, PlanetId target, PlanetId home) {
        List<RoundPlan> out = new ArrayList<>();
        if (!from.equals(target) && !b.adjacent(from).contains(target)) {
            return out;
        }
        for (int goal : ScenarioAims.toTake(b, target)) {
            if (!from.equals(target) && b.transportRoutesOf(b.me(), target).stream().noneMatch(r -> b.routePlanets(r).contains(from))) {
                List<Move> all = spare(b, from, target, goal, b.area(target, goal).unitLimit() + 2);
                if (all.stream().mapToInt(Move::count).sum() > b.enemyUnitsIn(target, goal).size()) {
                    overRoad(b, from, target, all, "Take area " + goal).ifPresent(orders ->
                            out.add(plan("Go for area " + goal + " of " + target.name(), orders, b, home)));
                }
            }
            for (int a = 0; a < b.areaCount(target); a++) {
                if (a == goal || !b.enemyUnitsIn(target, a).isEmpty() || !b.mayEnter(target, a) || from.equals(target)) {
                    continue;
                }
                List<Move> landing = spare(b, from, target, a, b.area(target, a).unitLimit());
                int landed = landing.stream().mapToInt(Move::count).sum() + b.unitsOf(b.me(), target, a).size();
                if (landed <= b.enemyUnitsIn(target, goal).size()) {
                    continue;
                }
                int from2 = a;
                overRoad(b, from, target, landing, "Land beside area " + goal).ifPresent(orders -> {
                    List<Order> both = new ArrayList<>(orders);
                    both.add(new Order(OrderKind.MOBILIZE, target.name(), "Then take area " + goal,
                            List.of(new Move("any", landed, target.name(), from2, goal)), List.of()));
                    out.add(plan("Land on " + target.name() + "/" + from2 + " and take area " + goal, both, b, home));
                });
            }
        }
        return out;
    }

    /** The area a scenario is lost in, filled up: by a guard token and by those that can be spared next door. */
    private static List<RoundPlan> hold(Board b, UnitLocation.InArea keep, PlanetId home) {
        PlanetId planet = keep.planet();
        int area = keep.areaIndex();
        if (!b.enemyUnitsIn(planet, area).isEmpty() || !b.mayEnter(planet, area)) {
            return List.of();
        }
        List<RoundPlan> out = new ArrayList<>();
        String where = "area " + area + " of " + planet.name();
        int room = b.area(planet, area).unitLimit() - b.unitsOn(planet).stream().filter(u -> b.areaIndexOf(u) == area).toList().size();
        List<Move> moves = new ArrayList<>();
        List<PlanetId> near = new ArrayList<>(List.of(planet));
        b.transportRoutesOf(b.me(), planet).forEach(r -> near.addAll(b.routePlanets(r)));
        for (PlanetId from : near.stream().distinct().toList()) {
            int left = room - moves.stream().mapToInt(Move::count).sum();
            if (left > 0) {
                moves.addAll(spare(b, from, planet, area, left));
            }
        }
        Order guard = new Order(OrderKind.DEFEND, planet.name(), "A guard token on it", List.of(new Move("any", 0, "", RoundPlan.ANY_AREA, area)), List.of());
        if (!moves.isEmpty()) {
            Order move = new Order(OrderKind.MOBILIZE, planet.name(), "Fill the area up", moves, List.of());
            out.add(plan("Hold " + where, List.of(move), b, home));
            out.add(plan("Hold and guard " + where, List.of(guard, move), b, home));
        }
        out.add(plan("Guard " + where, List.of(guard), b, home));
        return out;
    }

    /** Everybody one transport away joins the units on {@code at}, and they all go on to the area that decides the scenario in the same round. */
    private static List<RoundPlan> gather(Board b, PlanetId at, PlanetId target, PlanetId home) {
        List<RoundPlan> out = new ArrayList<>();
        int area = landingArea(b, at);
        boolean base = b.baseOf(b.me(), at).isPresent();
        if (at.equals(target) || !b.adjacent(at).contains(target) || area < 0 && !base) {
            return out;
        }
        int meet = area < 0 ? b.baseOf(b.me(), at).orElseThrow().areaIndex() : area;
        int room = b.area(at, meet).unitLimit() - b.unitsOf(b.me(), at, meet).size();
        List<Move> joining = new ArrayList<>();
        for (RouteId r : b.transportRoutesOf(b.me(), at)) {
            for (PlanetId other : b.routePlanets(r)) {
                int left = room - joining.stream().mapToInt(Move::count).sum();
                if (!other.equals(at) && !other.equals(target) && left > 0 && joining.stream().noneMatch(m -> m.from().equals(other.name()))) {
                    joining.addAll(spare(b, other, at, meet, left));
                }
            }
        }
        int joined = joining.stream().mapToInt(Move::count).sum();
        for (int goal : joined == 0 ? List.<Integer>of() : ScenarioAims.toTake(b, target)) {
            List<Move> all = new ArrayList<>(spare(b, at, target, goal, b.area(target, goal).unitLimit() + 2));
            all.add(new Move("any", joined, at.name(), meet, goal));
            if (all.stream().mapToInt(Move::count).sum() <= b.enemyUnitsIn(target, goal).size()) {
                continue;
            }
            overRoad(b, at, target, all, "All of them into area " + goal).ifPresent(orders -> {
                List<Order> both = new ArrayList<>(orders);
                both.add(both.size() - 1, new Order(OrderKind.MOBILIZE, at.name(), "Meet here first", joining, List.of()));
                out.add(plan("Gather on " + at.name() + " and take area " + goal + " of " + target.name(), both, b, home));
            });
        }
        return out;
    }

    /** The crystal that lies at {@code item}, carried to the nearest base it belongs in, as far as one order gets. */
    private static Optional<List<Order>> bringHome(Board b, UnitLocation.InArea item) {
        Map<PlanetId, Integer> distance = ScenarioAims.distances(b, item.planet());
        Optional<UnitLocation.InArea> home = ScenarioAims.homes(b).stream().min(Comparator.comparingInt(h -> distance.getOrDefault(h.planet(), 99)));
        if (home.isEmpty()) {
            return Optional.empty();
        }
        PlanetId next = nextOnTheWay(b, item.planet(), home.get().planet());
        int area = next.equals(home.get().planet()) ? home.get().areaIndex() : landingArea(b, next);
        return area < 0 || !b.mayEnter(next, area) ? Optional.empty()
                : overRoad(b, item.planet(), next, List.of(new Move("any", 1, item.planet().name(), item.areaIndex(), area)), "Carry it there");
    }

    private static PlanetId nextOnTheWay(Board b, PlanetId from, PlanetId target) {
        Map<PlanetId, Integer> left = ScenarioAims.distances(b, target);
        return left.getOrDefault(from, 0) == 0 ? from : b.adjacent(from).stream()
                .min(Comparator.comparingInt((PlanetId p) -> left.getOrDefault(p, 99))
                        .thenComparing(p -> b.transportRoutesOf(b.me(), p).stream().noneMatch(r -> b.routePlanets(r).contains(from)))
                        .thenComparing(PlanetId::name)).orElse(from);
    }

    /** The moves as one Mobilize on {@code to}, after the transport they need; empty where there is no base to build it. */
    private static Optional<List<Order>> overRoad(Board b, PlanetId from, PlanetId to, List<Move> moves, String why) {
        boolean road = from.equals(to) || b.transportRoutesOf(b.me(), to).stream().anyMatch(r -> b.routePlanets(r).contains(from));
        if (moves.isEmpty() || !road && b.baseOf(b.me(), from).isEmpty()) {
            return Optional.empty();
        }
        List<Order> orders = new ArrayList<>();
        if (!road) {
            orders.add(new Order(OrderKind.BUILD, from.name(), "The transport to " + to.name() + " first", List.of(),
                    List.of(new Buy("transport", 1, -1, to.name()))));
        }
        orders.add(new Order(OrderKind.MOBILIZE, to.name(), why, moves, List.of()));
        return Optional.of(orders);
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

    /** The enemy-free area a base would stand in: room for guards and what the area is worth, a conquest area before all others. */
    private static int landingArea(Board b, PlanetId target) {
        int best = -1;
        double bestValue = Double.NEGATIVE_INFINITY;
        for (int a = 0; a < b.areaCount(target); a++) {
            if (!b.enemyUnitsIn(target, a).isEmpty() || b.baseIn(target, a).isPresent()
                    || b.area(target, a).restriction() == AreaRestriction.FLYING_ONLY) {
                continue;
            }
            double v = b.area(target, a).unitLimit() * 2 + b.areaValue(target, a) + b.unitsOf(b.me(), target, a).size() * 3;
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
        int keep = b.baseOf(b.me(), from).isEmpty() || ScenarioAims.lastChance(b, b.me()) ? 0 : PlanTrial.enemiesInReach(b, from) > 0 ? 2 : 1;
        int baseArea = b.baseOf(b.me(), from).map(Base::areaIndex).orElse(-1);
        List<Unit> units = new ArrayList<>(b.unitsOf(b.me(), from));
        units.removeIf(u -> !mayEnter(b, u, target, area));
        // Whoever stands where a scenario is lost stays there.
        List<UnitLocation.InArea> keeps = ScenarioAims.keeps(b, b.me());
        units.removeIf(u -> u.inArea().filter(keeps::contains).isPresent());
        // One stays on every area that pays for it: points given up here are points not won there.
        for (int a = 0; a < b.areaCount(from); a++) {
            int held = a;
            if (a != baseArea && b.paysByItself(from, a) && b.enemyUnitsIn(from, a).isEmpty()) {
                units.stream().filter(u -> b.areaIndexOf(u) == held).min(Comparator.comparingDouble(u -> b.strength(u.id()))).ifPresent(units::remove);
            }
        }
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

    /** Everything in reach that can be spared, when that is more than what stands there; past Air Support only by whoever is on the planet already. */
    private static Optional<Order> attack(Board b, PlanetId target, int area) {
        return attackFrom(b, target, area, !b.closedToTransports(target, area) || b.hasOffensiveModule());
    }

    private static Optional<Order> attackFrom(Board b, PlanetId target, int area, boolean overRoads) {
        int room = b.area(target, area).unitLimit() + 2;
        List<Move> moves = new ArrayList<>(spare(b, target, target, area, room));
        int count = moves.stream().mapToInt(Move::count).sum();
        for (RouteId r : overRoads ? b.transportRoutesOf(b.me(), target) : List.<RouteId>of()) {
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
        return Optional.of(new Order(OrderKind.MOBILIZE, target.name(), "Into area " + area + " with everything that can be spared",
                moves, List.of()));
    }

    /**
     * Past Air Support: everybody lands in another area of the planet ({@code MOD-BG-060}, {@code
     * MOD-BG-070}), and a second Mobilize takes them into the one that counts. The area most of them
     * fit into, over the roads there are or the first one a base can build.
     */
    private static Optional<List<Order>> landBeside(Board b, PlanetId target, int goal) {
        List<PlanetId> roads = b.transportRoutesOf(b.me(), target).stream().flatMap(r -> b.routePlanets(r).stream())
                .filter(p -> !p.equals(target)).distinct().sorted(Comparator.comparing(PlanetId::name)).toList();
        List<List<PlanetId>> starts = new ArrayList<>();
        if (roads.isEmpty()) {
            b.basesOf(b.me()).stream().map(Base::planet).filter(p -> b.adjacent(p).contains(target)).forEach(p -> starts.add(List.of(p)));
        } else {
            starts.add(roads);
        }
        List<Order> best = null;
        int most = b.enemyUnitsIn(target, goal).size();
        for (List<PlanetId> from : starts) {
            for (int a = 0; a < b.areaCount(target); a++) {
                if (a == goal || !b.enemyUnitsIn(target, a).isEmpty() || !b.mayEnter(target, a) || b.closedToTransports(target, a)) {
                    continue;
                }
                List<Move> landing = new ArrayList<>();
                int landed = b.unitsOf(b.me(), target, a).size();
                for (PlanetId p : from) {
                    List<Move> more = spare(b, p, target, a, b.area(target, a).unitLimit() - landed);
                    landing.addAll(more);
                    landed += more.stream().mapToInt(Move::count).sum();
                }
                Optional<List<Order>> way = overRoad(b, from.get(0), target, landing, "Land beside area " + goal + ", which Air Support closes to transports");
                if (landed > most && way.isPresent()) {
                    most = landed;
                    best = new ArrayList<>(way.get());
                    best.add(new Order(OrderKind.MOBILIZE, target.name(), "Then take area " + goal,
                            List.of(new Move("any", landed, target.name(), a, goal)), List.of()));
                }
            }
        }
        return Optional.ofNullable(best);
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
                || b.paysByItself(planet, area)) && b.mayEnter(planet, area);
    }

    /** Our units in one area, and how many of them stay. */
    private record Stack(PlanetId planet, List<Unit> units, int keep) {
    }
}
