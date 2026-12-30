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
import ai.brain.wire.WireCodec;
import ai.tactician.Determinizer;
import engine.state.Base;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.ModuleType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.PlayerView;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A base game lost to a human player, 9 points to 21, as the AI (Aldaris) saw it when rounds 4 to 6
 * began. It founded a base on a poor area of Torus in round 4 and attacked another one there in
 * round 5, while area 1 of Antiga Prime, a conquest area, was held by few and then by nobody, and
 * Air Support closed the bases to its transports.
 */
class PlayForPointsTest {

    private static final PlayerId ME = new PlayerId("player2");
    private static final PlanetId ANTIGA = new PlanetId("antiga_prime");
    private static final PlanetId DYLAR = new PlanetId("dylar_iv");
    private static final PlanetId TORUS = new PlanetId("torus");

    private record Seen(SeatInput input, SeatMemory memory, Board board) {
    }

    private static Seen round(int round) {
        try (var in = PlayForPointsTest.class.getResourceAsStream("/positions/no-points-round-" + round + ".json")) {
            PlayerView view = (PlayerView) WireCodec.decode(PlayerView.class, WireCodec.mapper().readTree(in));
            SeatMemory memory = SeatMemory.fresh(ME);
            GameState state = Determinizer.sample(view, Games.CATALOG, memory, 1);
            return new Seen(new SeatInput(view, Games.ENGINE.legalCommands(state, ME), round), memory, new Board(view, Games.CATALOG));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static PlanTrial trial(long seed) {
        return new PlanTrial(ME, Games.CATALOG, seed, new Evaluator());
    }

    /** Points go to whoever stands there when the round ends (REGR-BG-110): the landing comes last, but for a reserve kept back. */
    @ParameterizedTest
    @CsvSource({"4, 1", "5, 1", "5, 2", "6, 1"})
    void theConquestAreaIsTakenLateInTheRound(int round, long seed) {
        Seen s = round(round);
        RoundPlan best = PlanDrafts.ranked(trial(seed), s.board(), s.input(), s.memory()).get(0).plan();
        List<Order> landings = best.orders().stream().filter(o -> !o.moves().isEmpty()).toList();
        assertEquals(1, landings.size(), best.toString());
        assertEquals(ANTIGA.name(), landings.get(0).planet(), best.toString());
        assertTrue(landings.get(0).moves().stream().allMatch(m -> m.toArea() == 1), best.toString());
        assertTrue(best.orders().indexOf(landings.get(0)) >= 2, best.toString());
        assertTrue(best.orders().stream().flatMap(o -> o.buys().stream()).noneMatch(x -> x.item().equals("base")), best.toString());
    }

    /** MOD-BG-060, MOD-BG-070: no transport gets to a base with Air Support, but whoever landed beside it may walk in. */
    @Test
    void aBaseWithAirSupportIsTakenFromTheAreaBesideIt() {
        Seen s = round(6);
        assertTrue(s.board().closedToTransports(DYLAR, 0));
        assertFalse(s.board().closedToTransports(DYLAR, 1));
        List<RoundPlan> onto = PlanDrafts.drafts(s.board()).stream().filter(p -> p.goal().startsWith("Take area 0 of dylar_iv")).toList();
        assertFalse(onto.isEmpty());
        for (RoundPlan p : onto) {
            assertTrue(p.goal().contains("from the area beside it"), p.goal());
            PlanTrial.Rehearsal r = trial(1).rehearse(p, s.input(), s.memory());
            assertEquals(List.of(), r.problems(), p.goal());
            Board end = new Board(Games.ENGINE.viewFor(r.end(), ME), Games.CATALOG);
            assertTrue(end.controls(ME, DYLAR, 0), p.goal());
        }
    }

    @Test
    void aPlanThatFliesIntoAirSupportHearsWhy() {
        Seen s = round(6);
        RoundPlan plan = new RoundPlan("", List.of(new Order(OrderKind.MOBILIZE, DYLAR.name(), "",
                List.of(new RoundPlan.Move("protoss_dragoon", 2, TORUS.name(), 0, 0)), List.of())), "");
        List<String> problems = trial(1).rehearse(plan, s.input(), s.memory()).problems();
        assertTrue(problems.stream().anyMatch(p -> p.contains("Air Support") && p.contains("second Mobilize")), problems.toString());
    }

    /** MOD-BW-140: Brood War sells a module that gets past Air Support, for the transports used. */
    @Test
    void anOffensiveModuleOpensTheWayPastAirSupport() {
        int worked = 0;
        for (long seed = 11; seed < 60 && worked == 0; seed++) {
            int[] rounds = {0};
            Games.Position pos = Games.playUntil(seed, true, x -> x.orders().isEmpty() && Games.topIs(x, Frame.PlanningFrame.class) && rounds[0]++ > 1);
            if (!Games.topIs(pos.state(), Frame.PlanningFrame.class)) {
                continue;
            }
            PlayerId me = pos.whoMayAct();
            PlayerId enemy = me.equals(Games.P1) ? Games.P2 : Games.P1;
            GameState state = Games.withModule(pos.state(), enemy, ModuleType.AIR_SUPPORT);
            SeatInput input = new SeatInput(Games.ENGINE.viewFor(state, me), Games.ENGINE.legalCommands(state, me), pos.commands());
            Board b = new Board(input.view(), Games.CATALOG);
            for (RoundPlan p : PlanDrafts.drafts(b)) {
                if (!p.goal().endsWith("with an Offensive module")) {
                    continue;
                }
                PlanTrial.Rehearsal r = new PlanTrial(me, Games.CATALOG, seed, new Evaluator()).rehearse(p, input, pos.memories().get(me));
                if (!r.problems().isEmpty()) {
                    continue; // no gas for it, or the attack leaves a base open
                }
                Order attack = p.orders().get(1);
                Optional<Base> target = b.baseOf(enemy, new PlanetId(attack.planet()));
                assertEquals(target.orElseThrow().areaIndex(), attack.moves().get(0).toArea());
                assertTrue(r.end().players().get(me).moduleCounts().containsKey(ModuleType.OFFENSIVE));
                worked++;
            }
        }
        assertTrue(worked > 0, "no game among the seeds where the module pays off");
    }

    /** Nobody is left without a plan because the last base is gone. */
    @Test
    void whoeverLostEveryBaseStillPlans() {
        Seen s = round(5);
        GameState g = Determinizer.sample(s.input().view(), Games.CATALOG, s.memory(), 1);
        var bases = g.bases();
        for (Base mine : s.board().basesOf(ME)) {
            bases = bases.minus(mine.id());
        }
        GameState state = new GameState(g.flow(), g.rng(), g.ruleset(), g.players(), g.planets(), g.routes(), g.units(), g.orders(),
                g.orderStacks(), bases, g.installations(), g.transports(), g.resourceCards(), g.eventCards(), g.eventDeck(), g.guardTokens(),
                g.conquestPointTokens(), g.transportImmunity(), g.scenarioItems(), g.forfeited(), g.undoPoints());
        PlayerView view = Games.ENGINE.viewFor(state, ME);
        SeatInput input = new SeatInput(view, Games.ENGINE.legalCommands(state, ME), 5);
        assertFalse(PlanDrafts.ranked(trial(1), new Board(view, Games.CATALOG), input, s.memory()).isEmpty());
    }
}
