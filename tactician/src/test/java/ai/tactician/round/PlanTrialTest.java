package ai.tactician.round;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.RoundPlan;
import ai.api.RoundPlan.Order;
import ai.api.RoundPlan.OrderKind;
import ai.brain.board.Board;
import ai.brain.eval.Evaluator;
import ai.brain.fixtures.Games;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Plans written by rule work when played out in the engine, and a plan that cannot work is told why. */
class PlanTrialTest {

    private static final Games.Position OPENING =
            Games.playUntil(11, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
    private static final PlayerId ME = OPENING.whoMayAct();
    private static final SeatInput INPUT = OPENING.inputFor(ME);
    private static final SeatMemory MEMORY = OPENING.memories().get(ME);
    private static final Board BOARD = new Board(INPUT.view(), Games.CATALOG);
    private static final PlanTrial TRIAL = new PlanTrial(ME, Games.CATALOG, 11, new Evaluator());

    private static RoundPlan expansion() {
        return PlanDrafts.drafts(BOARD).stream().filter(p -> p.goal().startsWith("Found a base on")).findFirst().orElseThrow();
    }

    private static Board after(RoundPlan plan) {
        PlanTrial.Rehearsal r = TRIAL.rehearse(plan, INPUT, MEMORY);
        assertTrue(r.completed(), "the round was played to its end");
        return new Board(Games.ENGINE.viewFor(r.end(), ME), Games.CATALOG);
    }

    @Test
    void theOpeningExpansionFoundsItsBase() {
        RoundPlan plan = expansion();
        assertEquals(List.of(), TRIAL.rehearse(plan, INPUT, MEMORY).problems());
        PlanetId target = new PlanetId(plan.goal().substring("Found a base on ".length()));
        Board end = after(plan);
        assertTrue(end.baseOf(ME, target).isPresent(), "a base stands on " + target);
        assertFalse(end.unitsOf(ME, target).isEmpty(), "and units guard it");
    }

    /** A base brings in only the resources of areas we stand in (REGR-BG-070). */
    @Test
    void anExpansionCanHoldTheAreasAroundItsBase() {
        int seen = 0;
        for (long seed = 11; seed < 40 && seen < 3; seed++) {
            Games.Position pos = Games.playUntil(seed, true, x -> Games.topIs(x, Frame.PlanningFrame.class));
            PlayerId me = pos.whoMayAct();
            SeatInput input = pos.inputFor(me);
            Board b = new Board(input.view(), Games.CATALOG);
            PlanTrial trial = new PlanTrial(me, Games.CATALOG, seed, new Evaluator());
            for (RoundPlan plan : PlanDrafts.drafts(b).stream().filter(p -> p.goal().endsWith("hold the areas around it")).toList()) {
                PlanTrial.Rehearsal r = trial.rehearse(plan, input, pos.memories().get(me));
                if (r.problems().isEmpty()) {
                    Board end = new Board(Games.ENGINE.viewFor(r.end(), me), Games.CATALOG);
                    PlanetId target = new PlanetId(plan.orders().stream().filter(o -> o.type() == OrderKind.MOBILIZE).findFirst().orElseThrow().planet());
                    assertTrue(end.baseOf(me, target).isPresent());
                    assertTrue(end.unitsOf(me, target).stream().map(end::areaIndexOf).distinct().count() > 1, plan.toString());
                    seen++;
                }
            }
        }
        assertTrue(seen > 0, "no opening offered such a plan");
    }

    /** ui-browser#88: the Build ran before anyone had landed. */
    @Test
    void aBuildBeforeTheLandingIsReported() {
        RoundPlan good = expansion();
        List<Order> orders = new ArrayList<>(good.orders());
        int land = -1;
        for (int i = 0; i < orders.size(); i++) {
            land = orders.get(i).type() == OrderKind.MOBILIZE ? i : land;
        }
        Order mobilize = orders.remove(land);
        orders.add(mobilize);
        List<String> problems = TRIAL.rehearse(new RoundPlan(good.goal(), orders, ""), INPUT, MEMORY).problems();
        assertTrue(problems.stream().anyMatch(p -> p.contains("you have neither a base nor a unit there")), problems.toString());
    }

    @Test
    void aMoveWithoutATransportIsReported() {
        PlanetId home = BOARD.basesOf(ME).get(0).planet();
        PlanetId far = BOARD.placedPlanets().stream().filter(p -> !p.equals(home) && BOARD.unitsOf(ME, p).isEmpty()
                && BOARD.transportRoutesOf(ME, p).isEmpty()
                && INPUT.legal().stream().anyMatch(c -> c instanceof engine.command.Command.PlaceOrder o && o.planet().equals(p)))
                .findFirst().orElseThrow();
        String unit = BOARD.unitsOf(ME, home).get(0).id().type().key();
        RoundPlan plan = new RoundPlan("", List.of(new Order(OrderKind.MOBILIZE, far.name(), "",
                List.of(new RoundPlan.Move(unit, 1, home.name(), RoundPlan.ANY_AREA, 0)), List.of())), "");
        List<String> problems = TRIAL.rehearse(plan, INPUT, MEMORY).problems();
        assertTrue(problems.stream().anyMatch(p -> p.contains("one transport away")), problems.toString());
    }

    @Test
    void theBestDraftHasNoFaultAndUsesFourOrders() {
        List<PlanDrafts.Tried> ranked = PlanDrafts.ranked(TRIAL, BOARD, INPUT, MEMORY);
        assertEquals(List.of(), ranked.get(0).problems());
        assertEquals(4, ranked.get(0).plan().orders().size());
    }

    /**
     * A move of units that are not built yet took the base's guards instead, and the base fell. The
     * units in the base's area stay when the plan names another area, and the plan hears why.
     */
    @Test
    void aBasesGuardsDoNotStandInForUnitsExpectedElsewhere() {
        for (long seed = 11; seed < 40; seed++) {
            Games.Position pos = Games.playUntil(seed, true, x -> Games.topIs(x, Frame.PlanningFrame.class));
            PlayerId me = pos.whoMayAct();
            SeatInput input = pos.inputFor(me);
            Board b = new Board(input.view(), Games.CATALOG);
            engine.state.Base base = b.basesOf(me).get(0);
            Optional<RoundPlan> good = PlanDrafts.drafts(b).stream().filter(p -> p.goal().startsWith("Found a base on")).findFirst();
            Optional<Order> land = good.flatMap(p -> p.orders().stream().filter(o -> o.type() == OrderKind.MOBILIZE).findFirst());
            // A kind of unit that stands in the base's area and in no other of the planet.
            Optional<String> guard = b.unitsOf(me, base.planet(), base.areaIndex()).stream().map(u -> u.id().type().key())
                    .filter(k -> b.unitsOf(me, base.planet()).stream().filter(u -> u.id().type().key().equals(k))
                            .allMatch(u -> b.areaIndexOf(u) == base.areaIndex())).findFirst();
            if (land.isEmpty() || guard.isEmpty() || !land.get().moves().get(0).from().equals(base.planet().name())) {
                continue;
            }
            RoundPlan plan = new RoundPlan("", List.of(new Order(OrderKind.MOBILIZE, land.get().planet(), "", List.of(new RoundPlan.Move(
                    guard.get(), 1, base.planet().name(), base.areaIndex() == 0 ? 1 : 0, land.get().moves().get(0).toArea())), List.of())), "");
            List<String> problems = new PlanTrial(me, Games.CATALOG, seed, new Evaluator())
                    .rehearse(plan, input, pos.memories().get(me)).problems();
            assertTrue(problems.stream().anyMatch(p -> p.contains("in the areas you named")), problems.toString());
            return;
        }
        org.junit.jupiter.api.Assertions.fail("no opening with such a guard among the seeds");
    }

    /** A Defend is resolved while the orders are placed and leaves its guard token on the area; a Mobilize without moves is no fault. */
    @Test
    void aDefendAndAReserveAreCarriedOut() {
        engine.state.Base base = BOARD.basesOf(ME).get(0);
        List<Order> orders = new ArrayList<>(expansion().orders().subList(0, 2));
        orders.add(new Order(OrderKind.MOBILIZE, base.planet().name(), "", List.of(), List.of()));
        orders.add(new Order(OrderKind.DEFEND, base.planet().name(), "",
                List.of(new RoundPlan.Move("any", 0, "", RoundPlan.ANY_AREA, base.areaIndex())), List.of()));
        PlanTrial.Rehearsal r = TRIAL.rehearse(new RoundPlan("", orders, ""), INPUT, MEMORY);
        assertTrue(r.completed(), "the round was played to its end");
        assertEquals(List.of(), r.problems());
        assertTrue(r.end().guardTokens().values().stream().anyMatch(g -> g.planet().equals(base.planet()) && g.areaIndex() == base.areaIndex()),
                () -> "no guard token on the base: " + r.end().guardTokens());
    }

    /** A resource card needs a base on its planet, so a lone unit on such an area elsewhere earns nothing. */
    @Test
    void noDraftSpreadsUnitsOverResourceAreasWithoutABase() {
        for (RoundPlan p : PlanDrafts.improvements(BOARD, expansion())) {
            for (Order o : p.orders()) {
                if (!o.purpose().startsWith("One unit into each")) {
                    continue;
                }
                PlanetId planet = new PlanetId(o.planet());
                for (RoundPlan.Move m : o.moves()) {
                    assertTrue(BOARD.baseOf(ME, planet).isPresent() || BOARD.area(planet, m.toArea()).conquestPoints() > 0
                            || BOARD.area(planet, m.toArea()).strategic(), p.goal() + ": " + m);
                }
            }
        }
    }

    /** A reserve attacked an area that was never ours and took a guard off a conquest area for it; the enemy walked in. */
    @Test
    void aReserveWithNothingToTakeBackStaysWhereItIs() {
        int checked = 0;
        for (long seed = 11; seed < 60 && checked < 5; seed++) {
            int[] rounds = {0};
            Games.Position pos = Games.playUntil(seed, true, x -> x.orders().isEmpty() && Games.topIs(x, Frame.PlanningFrame.class) && rounds[0]++ > 3);
            if (pos.state().orders().size() > 0 || !Games.topIs(pos.state(), Frame.PlanningFrame.class)) {
                continue;
            }
            PlayerId me = pos.whoMayAct();
            Board b = new Board(pos.inputFor(me).view(), Games.CATALOG);
            for (PlanetId p : b.placedPlanets()) {
                boolean free = false;
                for (int a = 0; a < b.areaCount(p); a++) {
                    free |= b.isEmpty(p, a) && (b.area(p, a).conquestPoints() > 0 || b.area(p, a).strategic());
                }
                if (free || b.basesOf(me).isEmpty() || b.enemyUnitsOn(p).isEmpty() || b.unitsOf(me, p).isEmpty()) {
                    continue;
                }
                String home = b.basesOf(me).get(0).planet().name();
                RoundPlan plan = new RoundPlan("", List.of(new Order(OrderKind.MOBILIZE, p.name(), "", List.of(), List.of()),
                        new Order(OrderKind.BUILD, home, "", List.of(), List.of()), new Order(OrderKind.RESEARCH, home, "", List.of(), List.of()),
                        new Order(OrderKind.RESEARCH, home, "", List.of(), List.of())), "");
                PlanTrial.Rehearsal r = new PlanTrial(me, Games.CATALOG, seed, new Evaluator()).rehearse(plan, pos.inputFor(me), pos.memories().get(me));
                Board end = new Board(Games.ENGINE.viewFor(r.end(), me), Games.CATALOG);
                assertEquals(b.enemyUnitsOn(p).size(), end.enemyUnitsOn(p).size(), "seed " + seed + ": no battle on " + p);
                checked++;
            }
        }
        assertTrue(checked > 0, "a planet shared with the enemy among the seeds");
    }
}
