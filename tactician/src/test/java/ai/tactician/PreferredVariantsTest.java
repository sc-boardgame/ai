package ai.tactician;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.plan.RankedPlacement;
import ai.brain.plan.SpecialOrderBudget;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatMemory;
import ai.brain.seat.SeatInput;
import engine.ReduceResult;
import engine.event.Event;
import engine.command.Command;
import engine.state.GameState;
import engine.state.Frame;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.view.EventRedactor;
import engine.state.PlayerId;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The Planning-phase search chooses among placements the planner considers viable, one per
 * (type, planet). Handing it both the ordinary and the gold token for the same order let a
 * two-sample rollout re-open a question the planner had already settled from the rules — and the
 * rollout cannot read it, because a forfeited order still draws an Event card the evaluator likes.
 * That is how the Medium bot kept spending gold tokens its Special Order Pool had no room for
 * ({@code SPO-BW-035}), the bug behind ui-browser#69.
 */
class PreferredVariantsTest {

    private static Command.PlaceOrder order(OrderType type, String planet, boolean special) {
        return new Command.PlaceOrder(new PlayerId("player1"), type, new PlanetId(planet), special);
    }

    @Test
    void keepsTheHigherRankedVariantOfEachOrderAndNothingElse() {
        Command.PlaceOrder plainBuild = order(OrderType.BUILD, "abaddon", false);
        Command.PlaceOrder goldBuild = order(OrderType.BUILD, "abaddon", true);
        Command.PlaceOrder mobilize = order(OrderType.MOBILIZE, "abaddon", false);
        Command.PlaceOrder elsewhere = order(OrderType.BUILD, "pridewater", false);
        List<RankedPlacement> ranked = List.of(
                new RankedPlacement(plainBuild, 90),
                new RankedPlacement(mobilize, 70),
                new RankedPlacement(goldBuild, 60),   // same order, gold: the planner ranked it below
                new RankedPlacement(elsewhere, 50));

        List<Command.PlaceOrder> kept = TacticalBot.preferredVariants(ranked).stream()
                .map(RankedPlacement::command).toList();

        assertEquals(List.of(plainBuild, mobilize, elsewhere), kept);
    }

    @Test
    void keepsTheGoldVariantWhenThePlannerRanksItFirst() {
        Command.PlaceOrder gold = order(OrderType.BUILD, "abaddon", true);
        Command.PlaceOrder plain = order(OrderType.BUILD, "abaddon", false);
        List<RankedPlacement> kept = TacticalBot.preferredVariants(
                List.of(new RankedPlacement(gold, 90), new RankedPlacement(plain, 80)));
        assertEquals(List.of(gold), kept.stream().map(RankedPlacement::command).toList());
    }

    /**
     * End to end over a whole Brood War Planning phase, both seats played by the Medium bot: a gold
     * token is only ever placed when the pool has room for it, or when no ordinary token of that
     * type is left to place instead. Before the variants were collapsed the rollout spent gold
     * tokens it could not execute even though the ordinary twin was sitting right there.
     */
    @Test
    void theMediumBotOnlySpendsGoldTokensItCanExecute() {
        int placements = 0;
        int goldOffered = 0;
        for (long seed : new long[] {11, 12, 13}) {
            Games.Position pos = Games.playUntil(seed, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
            GameState state = pos.state();
            Map<PlayerId, SeatMemory> memories = new HashMap<>(pos.memories());
            Map<PlayerId, TacticalBot> bots = new HashMap<>();
            for (PlayerId p : state.flow().turnOrder()) {
                bots.put(p, new TacticalBot(p, Games.CATALOG, PolicyProfile.DEFAULT, seed, TacticalBot.Budget.MEDIUM));
            }
            int guard = 0;
            while (Games.topIs(state, Frame.PlanningFrame.class) && guard++ < 40) {
                PlayerId actor = null;
                for (PlayerId p : state.flow().turnOrder()) {
                    if (!Games.ENGINE.legalCommands(state, p).isEmpty()) {
                        actor = p;
                        break;
                    }
                }
                if (actor == null) {
                    break;
                }
                List<Command> legal = Games.ENGINE.legalCommands(state, actor);
                SeatInput in = new SeatInput(Games.ENGINE.viewFor(state, actor), legal, guard);
                Decision d = bots.get(actor).decide(in, memories.get(actor));
                if (d.command() instanceof Command.PlaceOrder placed) {
                    placements++;
                    Board b = new Board(in.view(), Games.CATALOG);
                    if (legal.stream().anyMatch(c -> c instanceof Command.PlaceOrder p && p.special())) {
                        goldOffered++;
                    }
                    if (placed.special()
                            && SpecialOrderBudget.placementAdjustment(b, memories.get(actor), placed)
                                    == SpecialOrderBudget.DEAD) {
                        PlayerId who = actor;
                        assertFalse(legal.contains(new Command.PlaceOrder(who, placed.type(), placed.planet(), false)),
                                () -> "seed " + seed + ": spent a gold " + placed.type() + " on "
                                        + placed.planet().name() + " that cannot be executed, with the ordinary "
                                        + "token offered alongside it");
                    }
                }
                ReduceResult r = Games.ENGINE.reduce(state, d.command());
                state = ((ReduceResult.Reduced) r).state();
                memories.put(actor, memories.get(actor).afterDecision(d));
                for (Event e : ((ReduceResult.Reduced) r).events()) {
                    for (PlayerId q : state.flow().turnOrder()) {
                        memories.put(q, memories.get(q).afterEvent(EventRedactor.redact(e, q)));
                    }
                }
            }
        }
        assertTrue(placements >= 12, "expected a full Planning phase per seed, got " + placements + " placements");
        assertTrue(goldOffered > 0, "no gold token was ever offered — the test proves nothing");
    }
}
