package ai.playbook;

import ai.api.RoundPlan;
import ai.brain.board.Board;
import ai.brain.plan.SpecialOrderBudget;
import ai.brain.reflex.PaymentPlanner;
import ai.brain.reflex.Situation;
import ai.brain.seat.Decision;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatInput;
import engine.catalog.AreaRestriction;
import engine.catalog.BuildingDef;
import engine.catalog.Cost;
import engine.catalog.ResourceType;
import engine.catalog.UnitDef;
import engine.catalog.UnitType;
import engine.command.Command;
import engine.query.ComponentLimitQuery;
import engine.state.BuildStep;
import engine.state.Frame;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Carries a {@link RoundPlan} out as written: places its orders so that they execute in the plan's
 * order ({@code PLAN-BG-080}), reveals them in that order, makes exactly the planned moves and
 * purchases, and hands everything the plan leaves open to the reflex layer by answering empty.
 * Which plan order a token stands for travels with the token ({@link PlacedOrder#playInstance()}),
 * so the plan's purpose is known again when the token is revealed. What could not be done is
 * recorded in {@link #misses()} with the reason — a dry run reads it as the plan's faults.
 *
 * <p>One instance plays one round for one seat.
 */
public final class PlanExecutor {

    private static final String TAG = "plan:";
    public static final String NAME = "plan";

    private final RoundPlan plan;
    /** Purchases made so far per plan order and buy index: workers leave no trace in the frame. */
    private final Map<String, Integer> bought = new HashMap<>();
    /** Named purchases of the Builds executed so far, with why each may fail as the Build began: the engine skips a step that offers nothing. */
    private final Map<String, String> wanted = new java.util.LinkedHashMap<>();
    private final Set<Integer> revealed = new HashSet<>();
    private int defending = -1;
    /** An area of a planet. */
    private record Spot(PlanetId planet, int area) {
    }

    /** Where our units and bases stood as the round began: what a reserve takes back. Null before the first decision. */
    private Set<Spot> held;
    /** The reserve under way: its area and the units it sends there. */
    private Optional<Strike> strike = Optional.empty();

    private record Strike(int area, List<UnitId> units) {
    }
    private final Set<Miss> misses = new java.util.LinkedHashSet<>();

    /**
     * Something the plan asked for and the board did not allow. {@code serious} when an order lost
     * what it was for — a move, a base or a transport, or the whole order; a unit too few is not.
     */
    public record Miss(String what, boolean serious) {
    }

    public PlanExecutor(RoundPlan plan) {
        this.plan = plan;
    }

    public RoundPlan plan() {
        return plan;
    }

    /** What went wrong so far. Ask once the round is over: a Build under way still counts as short of what it has not bought yet. */
    public List<Miss> misses() {
        List<Miss> out = new ArrayList<>(misses);
        wanted.forEach((key, why) -> {
            int order = Integer.parseInt(key.substring(0, key.indexOf('/')));
            RoundPlan.Buy buy = plan.orders().get(order).buys().get(Integer.parseInt(key.substring(key.indexOf('/') + 1)));
            int missing = Math.max(1, buy.count()) - bought.getOrDefault(key, 0);
            if (missing > 0) {
                out.add(unbought(order, buy, missing, why));
            }
        });
        return out;
    }

    /** The plan's answer, or empty where the plan leaves the decision open. */
    public Optional<Decision> decide(Situation s) {
        if (held == null) {
            held = heldNow(s.board());
        }
        return switch (s.cluster()) {
            case PLANNING_PLACE_ORDER -> place(s);
            case EXECUTION_REVEAL -> reveal(s);
            case EXECUTION_EXECUTE_OR_EVENT -> execute(s);
            case DEFEND_MOVE_UNITS -> defend(s);
            case MOBILIZE_MOVE_UNITS -> mobilize(s);
            case BUILD_PURCHASES -> build(s);
            case RESEARCH -> research(s);
            default -> Optional.empty();
        };
    }

    // ---- planning ------------------------------------------------------------------------------

    private Optional<Decision> place(Situation s) {
        Set<Integer> placed = new HashSet<>(revealed);
        s.memory().ownOrders().forEach(o -> indexOf(o).ifPresent(placed::add));
        for (int i = 0; i < plan.orders().size(); i++) {
            RoundPlan.Order o = plan.orders().get(i);
            if (o.type() != RoundPlan.OrderKind.DEFEND || !revealed.add(i)) {
                continue;
            }
            placed.add(i);
            Optional<Command.UseDefendOrder> c = o.moves().isEmpty() ? Optional.empty() : s.offered(Command.UseDefendOrder.class).stream()
                    .filter(d -> d.planet().name().equals(o.planet()) && d.areaIndex() == o.moves().get(0).toArea()).findFirst();
            if (c.isPresent()) {
                defending = i;
                return Optional.of(s.decide(c.get(), NAME + ".defend"));
            }
            miss(i, "a Defend goes to an area you hold, once a round");
        }
        for (int i = plan.orders().size() - 1; i >= 0; i--) {
            if (placed.contains(i)) {
                continue;
            }
            RoundPlan.Order o = plan.orders().get(i);
            Optional<Command.PlaceOrder> token = token(s, o);
            if (token.isPresent()) {
                return Optional.of(s.decide(token.get(), NAME).withPlayInstance(TAG + i));
            }
            miss(i, "no " + o.type() + " token left, or no order may be placed there");
        }
        return Optional.empty();
    }

    /** Brings the Defend's units into its area, then sets the guard token by passing. */
    private Optional<Decision> defend(Situation s) {
        Optional<Frame.DefendFrame> frame = s.context().frame(Frame.DefendFrame.class);
        if (frame.isEmpty() || defending < 0) {
            return Optional.empty();
        }
        Board b = s.board();
        List<UnitId> credit = new ArrayList<>(frame.get().movedThisOrder());
        for (RoundPlan.Move m : plan.orders().get(defending).moves()) {
            int need = m.count();
            for (var it = credit.iterator(); it.hasNext() && need > 0; ) {
                if (isUnit(b, it.next(), m.unit())) {
                    it.remove();
                    need--;
                }
            }
            if (need <= 0) {
                continue;
            }
            for (Command c : s.input().legal()) {
                UnitId unit = c instanceof Command.MoveUnitForDefend mv ? mv.unit() : c instanceof Command.TransportUnitForDefend t ? t.unit() : null;
                if (unit == null) {
                    continue;
                }
                Unit u = b.state().units().get(unit);
                if (isMeant(b, u, m) && u.location() instanceof UnitLocation.InArea in
                        && (m.from().isEmpty() || in.planet().name().equals(m.from()))) {
                    return Optional.of(s.decide(c, NAME + ".defend"));
                }
            }
            miss(defending, need + " of " + m.count() + " " + m.unit() + " could not move into the area", false);
        }
        return s.offered(Command.PassDefendMoveUnits.class).stream().findFirst().map(p -> s.decide(p, NAME + ".defend"));
    }

    /** An ordinary token of the type, else a gold one the pool still has room for, else a Star. */
    private static Optional<Command.PlaceOrder> token(Situation s, RoundPlan.Order o) {
        OrderType type = OrderType.valueOf(o.type().name());
        PlanetId planet = new PlanetId(o.planet());
        return s.offered(Command.PlaceOrder.class).stream()
                .filter(c -> c.planet().equals(planet) && (c.type() == type || c.type() == OrderType.STAR))
                .filter(c -> SpecialOrderBudget.placementAdjustment(s.board(), s.memory(), c) > SpecialOrderBudget.DEAD)
                .min(Comparator.comparingInt(c -> (c.type() == OrderType.STAR ? 2 : 0) + (c.special() ? 1 : 0)));
    }

    // ---- execution -----------------------------------------------------------------------------

    private Optional<Decision> reveal(Situation s) {
        record Option(Command.RevealOrder command, int index, boolean doable) {
        }
        List<Option> options = new ArrayList<>();
        for (Command.RevealOrder c : s.offered(Command.RevealOrder.class)) {
            List<PlacedOrder> ours = s.memory().ownOrdersOn(c.planet());
            Optional<Integer> index = ours.isEmpty() ? Optional.empty() : indexOf(ours.get(ours.size() - 1));
            if (index.isEmpty()) {
                continue;
            }
            options.add(new Option(c, index.get(), canServe(s.board(), plan.orders().get(index.get()))));
        }
        return options.stream()
                .min(Comparator.comparing((Option o) -> !o.doable()).thenComparingInt(Option::index))
                .map(o -> s.decide(o.command(), NAME));
    }

    /** Whether the order could do any of what it is for if it were executed now. */
    private static boolean canServe(Board b, RoundPlan.Order o) {
        PlanetId planet = new PlanetId(o.planet());
        return switch (o.type()) {
            case RESEARCH -> b.baseOf(b.me(), planet).isPresent();
            case DEFEND -> true;
            case BUILD -> b.baseOf(b.me(), planet).isPresent() || !b.unitsOf(b.me(), planet).isEmpty();
            case MOBILIZE -> o.moves().isEmpty() ? anyoneInReach(b, planet) : o.moves().stream().anyMatch(m -> {
                PlanetId from = m.from().isEmpty() ? planet : new PlanetId(m.from());
                boolean reachable = from.equals(planet) || b.transportRoutesOf(b.me(), planet).stream()
                        .anyMatch(r -> b.routePlanets(r).contains(from));
                return reachable && b.unitsOf(b.me(), from).stream().anyMatch(u -> isMeant(b, u, m));
            });
        };
    }

    private Optional<Decision> execute(Situation s) {
        Optional<Integer> index = current(s);
        if (index.isEmpty()) {
            return Optional.empty();
        }
        revealed.add(index.get());
        RoundPlan.Order o = plan.orders().get(index.get());
        boolean reserve = o.type() == RoundPlan.OrderKind.MOBILIZE && o.moves().isEmpty();
        strike = reserve ? strike(s.board(), new PlanetId(o.planet())) : Optional.empty();
        if (reserve && strike.isEmpty()) {
            // Nothing to take back: the order is worth its Event card.
            Optional<Command.TakeEventCardOption> card = s.offered(Command.TakeEventCardOption.class).stream().findFirst();
            if (card.isPresent()) {
                return Optional.of(s.decide(card.get(), NAME + ".reserve"));
            }
        }
        List<Command.ExecuteOrder> executes = s.offered(Command.ExecuteOrder.class);
        OrderType type = OrderType.valueOf(o.type().name());
        Optional<Command.ExecuteOrder> execute = executes.stream()
                .filter(e -> e.starEffectiveType().orElse(type) == type)
                .min(Comparator.comparing(Command.ExecuteOrder::starTreatAsSpecial));
        boolean broke = o.type() == RoundPlan.OrderKind.BUILD && s.board().mine().workerPool().available() == 0
                && s.board().mine().resourceTokens().values().stream().allMatch(n -> n == 0);
        if (execute.isPresent() && canServe(s.board(), o) && !broke) {
            for (int i = 0; o.type() == RoundPlan.OrderKind.BUILD && i < o.buys().size(); i++) {
                wanted.put(index.get() + "/" + i, whyNot(s.board(), new PlanetId(o.planet()), o.buys().get(i)));
            }
            return Optional.of(s.decide(execute.get(), NAME));
        }
        String early = earlier(index.get());
        boolean spare = broke && o.buys().isEmpty(); // it had nothing particular to buy, so nothing is lost with it
        miss(index.get(), broke ? "no free workers are left to pay for anything, so it only drew an Event card" : switch (o.type()) {
            case MOBILIZE -> "none of the named units is in the areas you named, on the planet or one transport away from it";
            case BUILD -> "you have neither a base nor a unit there when it executes";
            case RESEARCH -> "you have no base there when it executes";
            case DEFEND -> "it is not executed from a stack";
        } + early, !spare);
        if (o.type() == RoundPlan.OrderKind.MOBILIZE && execute.isPresent() && anyoneInReach(s.board(), new PlanetId(o.planet()))) {
            return Optional.empty(); // other units may still be able to do something useful
        }
        return s.offered(Command.TakeEventCardOption.class).stream().findFirst().map(c -> s.decide(c, NAME));
    }

    private static Set<Spot> heldNow(Board b) {
        Set<Spot> out = new HashSet<>();
        for (PlanetId p : b.state().planets().keySet()) {
            for (int a = 0; a < b.areaCount(p); a++) {
                if (!b.unitsOf(b.me(), p, a).isEmpty() || b.baseIn(p, a).filter(x -> x.id().owner().equals(b.me())).isPresent()) {
                    out.add(new Spot(p, a));
                }
            }
        }
        return out;
    }

    /**
     * What a reserve does: takes back an area we held as the round began, or else walks onto a free
     * area that pays by itself, with units no other area needs. Empty when there is neither.
     */
    private Optional<Strike> strike(Board b, PlanetId planet) {
        List<Unit> spare = spare(b, planet);
        List<Integer> areas = new ArrayList<>();
        for (int a = 0; a < b.areaCount(planet); a++) {
            boolean lost = held.contains(new Spot(planet, a)) && !b.enemyUnitsIn(planet, a).isEmpty();
            if (lost || b.isEmpty(planet, a) && pays(b, planet, a)) {
                areas.add(a);
            }
        }
        areas.sort(Comparator.comparing((Integer a) -> b.enemyUnitsIn(planet, a).isEmpty())
                .thenComparing(a -> b.baseIn(planet, a).filter(x -> x.id().owner().equals(b.me())).isEmpty())
                .thenComparing(a -> -b.standingWorth(planet, a)));
        for (int a : areas) {
            List<Unit> enemies = b.enemyUnitsIn(planet, a);
            AreaRestriction only = b.area(planet, a).restriction();
            List<Unit> able = spare.stream()
                    .filter(u -> only != (b.def(u.id()).type() == UnitType.FLYING ? AreaRestriction.GROUND_ONLY : AreaRestriction.FLYING_ONLY))
                    .filter(u -> enemies.isEmpty() || enemies.stream().anyMatch(e -> b.canTarget(b.def(u.id()), b.def(e.id()))))
                    .sorted(Comparator.comparingDouble((Unit u) -> -b.strength(u.id())))
                    .limit(enemies.isEmpty() ? 1 : b.area(planet, a).unitLimit() + 2L).toList();
            if (!able.isEmpty() && (enemies.isEmpty() || able.size() > enemies.size() && strength(b, able) > strength(b, enemies))) {
                return Optional.of(new Strike(a, able.stream().map(Unit::id).toList()));
            }
        }
        return Optional.empty();
    }

    /** The units in reach that can leave: none from an area that pays by itself, and at most half of a base's. */
    private static List<Unit> spare(Board b, PlanetId planet) {
        Set<PlanetId> from = new HashSet<>(Set.of(planet));
        b.transportRoutesOf(b.me(), planet).forEach(r -> from.addAll(b.routePlanets(r)));
        List<Unit> out = new ArrayList<>();
        for (PlanetId p : from) {
            for (int a = 0; a < b.areaCount(p); a++) {
                List<Unit> units = b.unitsOf(b.me(), p, a);
                int stay = pays(b, p, a) ? units.size() : b.baseIn(p, a).isPresent() ? (units.size() + 1) / 2
                        : b.standingWorth(p, a) > 0 ? Math.min(1, units.size()) : 0;
                out.addAll(units.subList(stay, units.size()));
            }
        }
        return out;
    }

    /** Whether holding the area is worth something without a base: a conquest or a strategic area. */
    private static boolean pays(Board b, PlanetId planet, int area) {
        return b.area(planet, area).conquestPoints() > 0 || b.broodWar() && b.area(planet, area).strategic();
    }

    private static double strength(Board b, List<Unit> units) {
        return units.stream().mapToDouble(u -> b.strength(u.id())).sum();
    }

    /** The orders that should have come first but could not, as the end of a miss's reason. */
    private String earlier(int index) {
        List<String> held = new ArrayList<>();
        for (int i = 0; i < index; i++) {
            if (!revealed.contains(i)) {
                held.add(Integer.toString(i + 1));
            }
        }
        return held.isEmpty() ? "" : " (an enemy token on top held up order " + String.join(" and ", held) + ", so this one had to go first)";
    }

    private static boolean anyoneInReach(Board b, PlanetId planet) {
        return !b.unitsOf(b.me(), planet).isEmpty() || b.transportRoutesOf(b.me(), planet).stream()
                .flatMap(r -> b.routePlanets(r).stream()).anyMatch(p -> !b.unitsOf(b.me(), p).isEmpty());
    }

    private Optional<Integer> current(Situation s) {
        return s.memory().revealed().flatMap(PlanExecutor::indexOf).filter(i -> i < plan.orders().size());
    }

    private static Optional<Integer> indexOf(PlacedOrder o) {
        return o.playInstance().filter(i -> i.startsWith(TAG)).map(i -> Integer.parseInt(i.substring(TAG.length())));
    }

    // ---- mobilize ------------------------------------------------------------------------------

    private Optional<Decision> mobilize(Situation s) {
        Optional<Frame.MobilizeFrame> frame = s.context().frame(Frame.MobilizeFrame.class);
        Optional<Integer> index = current(s);
        if (frame.isEmpty() || index.isEmpty()) {
            return Optional.empty();
        }
        Board b = s.board();
        PlanetId planet = frame.get().planet();
        RoundPlan.Order order = plan.orders().get(index.get());
        if (order.moves().isEmpty()) {
            return strike.flatMap(x -> reserve(s, x));
        }
        // Units already moved by this order, by where they stand now: credited to the moves in turn.
        List<UnitId> credit = new ArrayList<>(frame.get().movedThisOrder());
        List<String> unmet = new ArrayList<>();
        for (RoundPlan.Move m : order.moves()) {
            int need = m.count();
            for (var it = credit.iterator(); it.hasNext() && need > 0; ) {
                UnitId id = it.next();
                Unit u = b.state().units().get(id);
                if (u == null || !isUnit(b, id, m.unit()) || b.areaIndexOf(u) != m.toArea()) {
                    continue;
                }
                it.remove();
                need--;
            }
            if (need <= 0) {
                continue;
            }
            if (outnumbered(b, planet, m.toArea(), order)) {
                unmet.add("area " + m.toArea() + " is held by a stronger force than the moves bring");
                continue;
            }
            Optional<Command> next = moveFor(s, planet, m);
            if (next.isPresent()) {
                return Optional.of(s.decide(next.get(), NAME + ".mobilize"));
            }
            unmet.add(need + " of " + m.count() + " " + m.unit() + " could not move from "
                    + (m.from().isEmpty() ? "anywhere" : m.from()) + (m.fromArea() >= 0 ? "/" + m.fromArea() : "") + " to "
                    + planet.name() + "/" + m.toArea() + ": " + whyNot(b, planet, m));
        }
        unmet.forEach(u -> miss(index.get(), u));
        if (frame.get().movedThisOrder().isEmpty() && !unmet.isEmpty()) {
            return Optional.empty(); // nothing of the plan is possible: let the reflex layer use the order
        }
        return s.offered(Command.PassMobilizeStep.class).stream().findFirst().map(p -> s.decide(p, NAME + ".mobilize"));
    }

    /** The reserve's next unit, then the pass that starts its battle. */
    private static Optional<Decision> reserve(Situation s, Strike to) {
        for (Command c : s.input().legal()) {
            if (c instanceof Command.MoveUnit m && m.destAreaIndex() == to.area() && to.units().contains(m.unit())
                    || c instanceof Command.TransportUnit t && !t.useOffensiveModule() && t.destAreaIndex() == to.area() && to.units().contains(t.unit())) {
                return Optional.of(s.decide(c, NAME + ".reserve"));
            }
        }
        return s.offered(Command.PassMobilizeStep.class).stream().findFirst().map(p -> s.decide(p, NAME + ".reserve"));
    }

    private static Optional<Command> moveFor(Situation s, PlanetId planet, RoundPlan.Move m) {
        Board b = s.board();
        Command best = null;
        int bestRank = Integer.MAX_VALUE;
        for (Command c : s.input().legal()) {
            UnitId unit;
            int dest;
            int rank = 0;
            switch (c) {
                case Command.MoveUnit mv -> {
                    unit = mv.unit();
                    dest = mv.destAreaIndex();
                }
                case Command.TransportUnit t -> {
                    unit = t.unit();
                    dest = t.destAreaIndex();
                    rank += t.useOffensiveModule() ? 4 : 0;
                }
                case Command.MoveUnitsFromLeadershipCard l -> {
                    if (l.areaIndex() == m.toArea() && l.units().size() <= m.count()
                            && l.units().stream().allMatch(u -> isUnit(b, u, m.unit()))) {
                        return Optional.of(l);
                    }
                    continue;
                }
                default -> {
                    continue;
                }
            }
            if (dest != m.toArea() || !isUnit(b, unit, m.unit())
                    || !(b.state().units().get(unit).location() instanceof UnitLocation.InArea in)) {
                continue;
            }
            if (!m.from().isEmpty() && !in.planet().name().equals(m.from())) {
                continue;
            }
            if (!isMeant(b, b.state().units().get(unit), m)) {
                continue;
            }
            if (m.fromArea() >= 0 && in.areaIndex() != m.fromArea()) {
                rank += 2;
            }
            if (b.unitsOf(b.me(), in.planet(), in.areaIndex()).size() == 1) {
                rank += 1;
            }
            if (rank < bestRank) {
                bestRank = rank;
                best = c;
            }
        }
        return Optional.ofNullable(best);
    }

    private static String whyNot(Board b, PlanetId planet, RoundPlan.Move m) {
        PlanetId from = m.from().isEmpty() ? planet : new PlanetId(m.from());
        List<Unit> there = b.unitsOf(b.me(), from).stream().filter(u -> isUnit(b, u.id(), m.unit())).toList();
        if (there.isEmpty()) {
            return "you have none there";
        }
        if (there.stream().noneMatch(u -> isMeant(b, u, m))) {
            return "you have none in that area, and the ones in your base's area stay as its guards";
        }
        if (!from.equals(planet) && b.transportRoutesOf(b.me(), planet).stream().noneMatch(r -> b.routePlanets(r).contains(from))) {
            return "you have no transport between the two planets";
        }
        return switch (b.area(planet, m.toArea()).restriction()) {
            case FLYING_ONLY -> "the area takes flying units only, or is full";
            case GROUND_ONLY -> "the area takes ground units only, or is full";
            default -> "the area is full, or a second enemy area would be entered";
        };
    }

    /** Whether the order's own moves would walk into an area that holds more than they bring. */
    private static boolean outnumbered(Board b, PlanetId planet, int area, RoundPlan.Order order) {
        List<Unit> enemies = b.enemyUnitsIn(planet, area);
        if (enemies.isEmpty()) {
            return false;
        }
        int count = 0;
        double strength = 0;
        for (Unit u : b.unitsOf(b.me(), planet, area)) {
            count++;
            strength += b.strength(u.id());
        }
        if (count > 0) {
            return false; // already committed
        }
        for (RoundPlan.Move m : order.moves()) {
            if (m.toArea() != area) {
                continue;
            }
            PlanetId from = m.from().isEmpty() ? planet : new PlanetId(m.from());
            for (Unit u : b.unitsOf(b.me(), from).stream().filter(x -> isMeant(b, x, m)).limit(m.count()).toList()) {
                count++;
                strength += b.strength(u.id());
            }
        }
        double enemy = enemies.stream().mapToDouble(u -> b.strength(u.id())).sum();
        return count < enemies.size() || strength < enemy * 0.7;
    }

    // ---- build ---------------------------------------------------------------------------------

    private Optional<Decision> build(Situation s) {
        Optional<Frame.BuildFrame> frame = s.context().frame(Frame.BuildFrame.class);
        Optional<Integer> index = current(s);
        if (frame.isEmpty() || index.isEmpty()) {
            return Optional.empty();
        }
        RoundPlan.Order order = plan.orders().get(index.get());
        BuildStep step = frame.get().step();
        boolean later = false;
        for (int i = 0; i < order.buys().size(); i++) {
            RoundPlan.Buy buy = order.buys().get(i);
            String key = index.get() + "/" + i;
            int need = Math.max(1, buy.count()) - bought.getOrDefault(key, 0);
            if (need <= 0) {
                continue;
            }
            BuildStep at = stepOf(s.board(), buy);
            if (at.compareTo(step) > 0) {
                later = true;
            }
            if (at != step) {
                continue;
            }
            Optional<Command> c = purchase(s, buy, need);
            if (c.isPresent()) {
                bought.merge(key, c.get() instanceof Command.BuildWorkers w ? w.count() : 1, Integer::sum);
                return Optional.of(s.decide(PaymentPlanner.recompose(s.board(), c.get()), NAME + ".build"));
            }
            wanted.put(key, whyNot(s.board(), frame.get().planet(), buy));
        }
        boolean lastBuild = true;
        for (int i = 0; i < plan.orders().size(); i++) {
            lastBuild &= i == index.get() || revealed.contains(i) || plan.orders().get(i).type() == RoundPlan.OrderKind.MOBILIZE;
        }
        if (order.buys().isEmpty() || (!later && lastBuild)) {
            return Optional.empty(); // workers left over at the round's end are wasted: the reflex layer spends them
        }
        return s.offered(Command.PassBuildStep.class).stream().findFirst().map(p -> s.decide(p, NAME + ".build"));
    }

    private static BuildStep stepOf(Board b, RoundPlan.Buy buy) {
        String item = norm(buy.item());
        if (item.equals("base")) {
            return BuildStep.BASE;
        }
        if (item.equals("worker") || item.equals("workers") || item.equals("transport")) {
            return BuildStep.UNITS;
        }
        boolean unit = b.catalog().units().keySet().stream().anyMatch(u -> names(buy.item(), u.key(), b.def(u).printedName()));
        return unit ? BuildStep.UNITS : BuildStep.UPGRADES;
    }

    private static Optional<Command> purchase(Situation s, RoundPlan.Buy buy, int need) {
        Board b = s.board();
        String item = norm(buy.item());
        if (item.equals("worker") || item.equals("workers")) {
            Optional<Command> free = s.offered(Command.BuildFreeWorker.class).stream().map(Command.class::cast).findFirst();
            return free.or(() -> s.offered(Command.BuildWorkers.class).stream().filter(c -> c.count() <= need && !c.useSpecialDiscount())
                    .max(Comparator.comparingInt(Command.BuildWorkers::count)).map(Command.class::cast));
        }
        if (item.equals("transport")) {
            PlanetId to = new PlanetId(buy.toPlanet());
            Optional<Command> free = s.offered(Command.BuildFreeTransport.class).stream()
                    .filter(c -> b.routePlanets(c.route()).contains(to)).map(Command.class::cast).findFirst();
            return free.or(() -> s.offered(Command.BuildTransport.class).stream()
                    .filter(c -> b.routePlanets(c.route()).contains(to)).map(Command.class::cast).findFirst());
        }
        if (item.equals("base")) {
            return s.offered(Command.BuildBase.class).stream()
                    .min(Comparator.comparingInt(c -> c.areaIndex() == buy.area() ? 0 : 1)).map(Command.class::cast);
        }
        Frame.BuildFrame frame = s.context().frame(Frame.BuildFrame.class).orElseThrow();
        Optional<Command> unit = s.offered(Command.BuildUnit.class).stream()
                .filter(c -> names(buy.item(), c.unit().key(), b.def(c.unit()).printedName()))
                .max(Comparator.comparingDouble(c -> (c.areaIndex() == buy.area() ? 100 : 0) - c.destroys().size()
                        + (b.baseIn(frame.planet(), c.areaIndex()).isPresent() ? 2 : 0)
                        + b.unitsOf(b.me(), frame.planet(), c.areaIndex()).size() * 0.5
                        - b.enemyUnitsIn(frame.planet(), c.areaIndex()).size()))
                .map(Command.class::cast);
        return unit.or(() -> s.offered(Command.PurchaseBuildingOrModule.class).stream().filter(c -> switch (c.upgrade()) {
            case Command.PurchaseBuildingOrModule.Upgrade.Building x -> {
                BuildingDef d = b.catalog().buildings().get(x.id());
                yield names(buy.item(), x.id().key(), d.printedName());
            }
            case Command.PurchaseBuildingOrModule.Upgrade.Module x ->
                    names(buy.item().replaceAll("(?i)[ _]module$", ""), x.id().type().name(), x.id().type().name());
        }).map(Command.class::cast).findFirst());
    }

    private static String whyNot(Board b, PlanetId planet, RoundPlan.Buy buy) {
        String item = norm(buy.item());
        if (item.equals("base")) {
            return b.baseOf(b.me(), planet).isPresent() ? "you already have a base there"
                    : b.unitsOf(b.me(), planet).isEmpty() ? "you have no unit there to found it with" : "not enough resources left";
        }
        if (item.equals("transport") && b.transportRoutesOf(b.me(), planet).stream()
                .anyMatch(r -> b.routePlanets(r).contains(new PlanetId(buy.toPlanet())))) {
            return "you already have one on that route";
        }
        if (b.baseOf(b.me(), planet).isEmpty()) {
            return "only a base can be built where you have none";
        }
        for (var u : b.catalog().units().keySet()) {
            UnitDef d = b.def(u);
            if (!names(buy.item(), u.key(), d.printedName())) {
                continue;
            }
            if (ComponentLimitQuery.unitsInPlay(b.state(), b.me(), u) >= ComponentLimitQuery.unitComponentLimit(b.catalog(), u)) {
                return "all pieces of that unit are on the board already";
            }
            if (!b.canBuildUnitType(b.me(), u)) {
                return "you do not have the building it needs";
            }
        }
        return "not enough free workers or resources, the build limit is reached, or the name is unknown";
    }

    // ---- research ------------------------------------------------------------------------------

    private Optional<Decision> research(Situation s) {
        Optional<Integer> index = current(s);
        if (index.isEmpty()) {
            return Optional.empty();
        }
        for (RoundPlan.Buy buy : plan.orders().get(index.get()).buys()) {
            Optional<Command.PurchaseTechnology> c = s.offered(Command.PurchaseTechnology.class).stream()
                    .filter(t -> norm(t.techName()).equals(norm(buy.item()))).findFirst();
            if (c.isPresent()) {
                return Optional.of(s.decide(PaymentPlanner.recompose(s.board(), c.get()), NAME + ".research"));
            }
        }
        return Optional.empty();
    }

    // ---- what the plan leaves open -------------------------------------------------------------

    /**
     * The input for whoever answers what the plan leaves open: without the purchases that would
     * eat what a later order of the plan is going to pay for.
     */
    public SeatInput open(Situation s) {
        Map<ResourceType, Integer> reserve = reserve(s.board());
        if (reserve.isEmpty() || s.offered(Command.PassBuildStep.class).isEmpty() && s.offered(Command.PurchaseTechnology.class).isEmpty()) {
            return s.input();
        }
        Map<ResourceType, Integer> room = PaymentPlanner.room(s.board());
        int workers = s.board().mine().workerPool().available();
        int reserved = reserve.values().stream().mapToInt(Integer::intValue).sum();
        if (workers < reserved || reserve.entrySet().stream().anyMatch(e -> room.getOrDefault(e.getKey(), 0) < e.getValue())) {
            return s.input(); // the later purchase is lost already: saving for it would waste the rest too
        }
        List<Command> left = s.input().legal().stream().filter(c -> PaymentPlanner.paymentOf(c).map(p -> {
            Map<ResourceType, Integer> price = PaymentPlanner.priceOf(s.board(), p);
            return workers - price.values().stream().mapToInt(Integer::intValue).sum() >= reserved
                    && reserve.entrySet().stream().allMatch(e ->
                    room.getOrDefault(e.getKey(), 0) - price.getOrDefault(e.getKey(), 0) >= e.getValue());
        }).orElse(true)).toList();
        return left.isEmpty() ? s.input() : new SeatInput(s.input().view(), left, s.input().seq());
    }

    /** What the named purchases of the Builds still to come cost. */
    private Map<ResourceType, Integer> reserve(Board b) {
        Map<ResourceType, Integer> out = new EnumMap<>(ResourceType.class);
        for (int i = 0; i < plan.orders().size(); i++) {
            if (revealed.contains(i) || plan.orders().get(i).type() != RoundPlan.OrderKind.BUILD) {
                continue;
            }
            for (RoundPlan.Buy buy : plan.orders().get(i).buys()) {
                costOf(b, buy).ifPresent(c -> {
                    int n = Math.max(1, buy.count());
                    if (c.mineral() > 0) {
                        out.merge(ResourceType.MINERAL, c.mineral() * n, Integer::sum);
                    }
                    if (c.gas() > 0) {
                        out.merge(ResourceType.GAS, c.gas() * n, Integer::sum);
                    }
                });
            }
        }
        return out;
    }

    private static Optional<Cost> costOf(Board b, RoundPlan.Buy buy) {
        var race = b.mine().faction().race();
        return switch (norm(buy.item())) {
            case "base" -> Optional.of(b.catalog().bases().get(race).cost());
            case "transport" -> Optional.of(b.catalog().transports().get(race).cost());
            case "worker", "workers" -> Optional.of(b.catalog().workers().get(race).cost());
            default -> b.catalog().units().values().stream().filter(u -> names(buy.item(), u.id().key(), u.printedName()))
                    .map(UnitDef::cost).findFirst();
        };
    }

    // ---- names ---------------------------------------------------------------------------------

    private void miss(int index, String why) {
        miss(index, why, true);
    }

    private void miss(int index, String why, boolean serious) {
        misses.add(new Miss(name(index) + why, serious));
    }

    private Miss unbought(int index, RoundPlan.Buy buy, int missing, String why) {
        boolean serious = norm(buy.item()).equals("base") || norm(buy.item()).equals("transport");
        return new Miss(name(index) + missing + " " + buy.item() + " could not be bought: " + why, serious);
    }

    private String name(int index) {
        RoundPlan.Order o = plan.orders().get(index);
        return "order " + (index + 1) + " (" + o.type() + " " + o.planet() + "): ";
    }

    /**
     * Whether the move may take this unit of its planet: one in the area the plan names, or one of
     * the same kind that stands elsewhere by now. A unit in our base's area is its guard and never
     * stands in for one the plan expected in another area.
     */
    private static boolean isMeant(Board b, Unit u, RoundPlan.Move m) {
        if (!isUnit(b, u.id(), m.unit()) || !(u.location() instanceof UnitLocation.InArea in)) {
            return false;
        }
        return m.fromArea() < 0 || in.areaIndex() == m.fromArea()
                || b.baseOf(b.me(), in.planet()).filter(base -> base.areaIndex() == in.areaIndex()).isEmpty();
    }

    private static boolean isUnit(Board b, UnitId id, String wanted) {
        return norm(wanted).equals("any") || names(wanted, id.type().key(), b.def(id).printedName());
    }

    /** Whether {@code said} names the thing: by its key, its key without the race, or its printed name. */
    static boolean names(String said, String key, String printed) {
        String n = norm(said);
        return n.equals(norm(key)) || n.equals(norm(key.replaceFirst("^(terran|zerg|protoss)_", ""))) || n.equals(norm(printed));
    }

    private static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").replaceFirst("^(terran|zerg|protoss)(?=.)", "");
    }
}
