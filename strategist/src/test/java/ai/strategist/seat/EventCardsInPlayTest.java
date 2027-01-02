package ai.strategist.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.Choice;
import ai.api.Json;
import ai.api.Plan;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.brain.fixtures.Games;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.strategist.client.StrategistClient;
import engine.ReduceResult;
import engine.catalog.EventCardEffect;
import engine.event.Event;
import engine.query.BattleQuery;
import engine.reduce.applier.Applier;
import engine.state.BattleSide;
import engine.state.UnitId;
import engine.command.Command;
import engine.query.EventCardTurnQuery;
import engine.state.BattleStep;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.OrderType;
import engine.state.PlayerId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** An Event card in play that may be used now is put to the strategist, and his answer is what happens. */
class EventCardsInPlayTest {

    /** The first position like this in one of a few games. */
    private static Games.Position at(Predicate<GameState> wanted) {
        for (long seed = 1; seed < 100; seed++) {
            Games.Position p = Games.playUntil(seed, seed % 2 == 0, wanted);
            if (wanted.test(p.state())) {
                return p;
            }
        }
        throw new AssertionError("no such position");
    }

    /** Whether the first player who may act has a command like this. */
    private static boolean mayAct(GameState s, Predicate<Command> wanted) {
        return s.flow().turnOrder().stream().map(p -> Games.ENGINE.legalCommands(s, p))
                .filter(legal -> !ai.brain.reflex.CommandKinds.waits(legal)).findFirst()
                .filter(legal -> legal.stream().anyMatch(wanted)).isPresent();
    }

    private static boolean inPlay(GameState s, PlayerId p, Class<? extends EventCardEffect> effect) {
        return EventCardTurnQuery.heldInPlayAreaCardWithEffect(s, Games.CATALOG, p, effect).isPresent();
    }

    /** Plans with the best draft or what is left of the plan, and answers a question with the option that starts like this. */
    static final class Picks implements StrategistClient {
        final List<SituationReport> questions = new ArrayList<>();
        private final String start;

        Picks(String start) {
            this.start = start;
        }

        @Override
        public Answer ask(SituationReport r, Duration patience) {
            RoundPlan plan = !r.candidates().isEmpty() ? Json.read(r.candidates().get(0).command(), RoundPlan.class)
                    : r.lastPlan().map(Plan::plan).orElse(RoundPlan.empty());
            Choice choice = Choice.NONE;
            if (r.callKind() == CallKind.CHOICE) {
                questions.add(r);
                List<String> options = r.question().options();
                int i = 0;
                while (i < options.size() && !options.get(i).startsWith(start)) {
                    i++;
                }
                assertTrue(i < options.size(), start + " is none of " + options);
                choice = new Choice("", List.of(i + 1));
            }
            return Answer.of(new Plan(r.seat(), r.seq(), r.callKind(), r.assumptions(), plan, choice, Usage.NONE, ""));
        }
    }

    record Played(Decision decision, PlanSeat seat, Picks client, PlayerId me, SeatInput input, SeatMemory memory) {
    }

    static Played play(Games.Position at, PlayerId me, String pick) {
        Picks client = new Picks(pick);
        PlanSeat seat = new PlanSeat(me, Games.CATALOG, 11, client, "g", Duration.ofSeconds(60));
        SeatInput input = at.inputFor(me);
        Decision d = seat.decide(input, at.memories().get(me));
        assertInstanceOf(ReduceResult.Reduced.class, Games.ENGINE.reduce(at.state(), d.command()), d.command().toString());
        return new Played(d, seat, client, me, input, at.memories().get(me));
    }

    private static final Predicate<GameState> PREEMPTIVE = s -> s.flow().stack().get(0) instanceof Frame.PlanningFrame f
            && !f.pendingPreemptiveActionChoices().isEmpty();

    @Test
    void preemptiveActionIsAskedAboutWithTheRoundsPlanInView() {
        Games.Position at = at(PREEMPTIVE);
        PlayerId me = at.whoMayAct();
        Played p = play(at, me, "MOBILIZE on ");
        Command.UsePreemptiveAction used = assertInstanceOf(Command.UsePreemptiveAction.class, p.decision().command());
        assertEquals(OrderType.MOBILIZE, used.type());
        SituationReport asked = p.client().questions.get(0);
        assertTrue(asked.question().text().contains("Preemptive Action"), asked.question().text());
        assertTrue(asked.question().options().contains("None now: keep the card for a later round"), asked.question().options().toString());
        assertEquals(p.seat().history().get(0).plan(), asked.lastPlan().orElseThrow().plan(), "the round is planned first");
    }

    @Test
    void preemptiveActionCanBeKept() {
        Games.Position at = at(PREEMPTIVE);
        assertInstanceOf(Command.DeclinePreemptiveAction.class, play(at, at.whoMayAct(), "None now").decision().command());
    }

    @Test
    void thePlansFourOrdersAreStillPlacedAfterTheExtraOne() {
        Games.Position at = at(PREEMPTIVE);
        PlayerId me = at.whoMayAct();
        Played p = play(at, me, "MOBILIZE on ");
        GameState state = ((ReduceResult.Reduced) Games.ENGINE.reduce(at.state(), p.decision().command())).state();
        SeatMemory memory = p.memory().afterDecision(p.decision());
        for (int seq = 1000; state.flow().stack().get(0) instanceof Frame.PlanningFrame && seq < 1100; seq++) {
            for (PlayerId who : state.flow().turnOrder()) {
                List<Command> legal = Games.ENGINE.legalCommands(state, who);
                if (ai.brain.reflex.CommandKinds.waits(legal)) {
                    continue;
                }
                Decision d;
                if (who.equals(me)) {
                    d = p.seat().decide(new SeatInput(Games.ENGINE.viewFor(state, me), legal, seq), memory);
                    memory = memory.afterDecision(d);
                } else {
                    d = new ai.brain.reflex.ReflexBot(who, Games.CATALOG, ai.brain.profile.PolicyProfile.DEFAULT, 11)
                            .decide(new SeatInput(Games.ENGINE.viewFor(state, who), legal, seq), SeatMemory.fresh(who));
                }
                ReduceResult.Reduced next = (ReduceResult.Reduced) Games.ENGINE.reduce(state, d.command());
                state = next.state();
                break;
            }
        }
        long defends = p.seat().history().get(0).plan().orders().stream().filter(o -> o.type() == RoundPlan.OrderKind.DEFEND).count();
        assertEquals(5 - defends, memory.ownOrders().size());
        // The strategist is told of the extra token and has it among the orders of the plan he goes on with.
        assertTrue(p.seat().history().stream().filter(c -> c.kind() == CallKind.REVISE).allMatch(PlanSeat.Chosen::byStrategist), p.seat().history().toString());
    }

    @Test
    void unexpectedActionIsAskedAbout() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.PlanningFrame f && f.pending().isEmpty()
                && !f.pendingUnexpectedActionChoices().isEmpty() && mayAct(s, c -> c instanceof Command.UseUnexpectedAction u && u.type() == OrderType.MOBILIZE));
        assertInstanceOf(Command.UseUnexpectedAction.class, play(at, at.whoMayAct(), "MOBILIZE on ").decision().command());
        assertInstanceOf(Command.DeclineUnexpectedAction.class, play(at, at.whoMayAct(), "None now").decision().command());
    }

    private static final Predicate<GameState> DOUBLE_TIME = s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f
            && f.pendingOrderRevealReactions().isEmpty() && f.revealed().isPresent() && f.revealed().get().type() == OrderType.BUILD
            && inPlay(s, f.current(), EventCardEffect.AllowsWorkersRecalledBeforeOrderExecution.class)
            && !s.players().get(f.current()).workerPool().working().isEmpty();

    @Test
    void doubleTimeIsAskedAboutBeforeABuild() {
        Games.Position at = at(DOUBLE_TIME);
        Played used = play(at, at.whoMayAct(), "Double Time");
        assertInstanceOf(Command.UseDoubleTime.class, used.decision().command());
        assertTrue(used.client().questions.get(0).question().text().contains("You revealed your BUILD"));
        Played kept = play(at, at.whoMayAct(), "No card now");
        assertEquals(1, kept.client().questions.size());
        assertFalse(kept.decision().command() instanceof Command.UseDoubleTime, "what he keeps is not used by rule");
    }

    @Test
    void desperateMeasuresIsAskedAboutBeforeAGoldOrder() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f && f.pendingOrderRevealReactions().isEmpty()
                && f.revealed().filter(o -> o.special()).isPresent() && inPlay(s, f.current(), EventCardEffect.ExecutesRevealedSpecialOrderOutsidePool.class)
                && Games.ENGINE.legalCommands(s, f.current()).stream().anyMatch(c -> c instanceof Command.UseDesperateMeasures)
                && !engine.query.SpecialOrderQuery.controlsStrategicAreaOn(s, Games.CATALOG, f.current(), planetOf(s, f)));
        assertInstanceOf(Command.UseDesperateMeasures.class, play(at, at.whoMayAct(), "Desperate Measures").decision().command());
        assertFalse(play(at, at.whoMayAct(), "No card now").decision().command() instanceof Command.UseDesperateMeasures);
    }

    @Test
    void aStrategyCardsOfferIsAskedAbout() {
        Predicate<GameState> open = s -> s.flow().stack().get(0) instanceof Frame.RegroupingFrame f && !f.pendingStrategyChoices().isEmpty();
        Games.Position draw = at(s -> open.test(s) && mayAct(s, c -> c instanceof Command.UseProgressiveStrategy));
        assertInstanceOf(Command.UseProgressiveStrategy.class, play(draw, draw.whoMayAct(), "Progressive Strategy").decision().command());
        assertInstanceOf(Command.DeclineStrategyChoice.class, play(draw, draw.whoMayAct(), "Not this round").decision().command());
        Games.Position take = at(s -> open.test(s) && mayAct(s, c -> c instanceof Command.UseSpecializedStrategy u
                && s.players().get(u.player()).discardPile().size() > 2));
        Played p = play(take, take.whoMayAct(), "Take ");
        assertInstanceOf(Command.UseSpecializedStrategy.class, p.decision().command());
        assertTrue(p.client().questions.get(0).question().options().size() > 2, "which cards is his choice too");
    }

    @Test
    void subtlePlanningIsOneOfTheAnswersToTheLeadershipChoice() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.RegroupingFrame && s.flow().turnOrder().stream()
                .anyMatch(p -> Games.ENGINE.legalCommands(s, p).stream().anyMatch(c -> c instanceof Command.UseSubtlePlanning)));
        PlayerId me = at.state().flow().turnOrder().stream().filter(p -> Games.ENGINE.legalCommands(at.state(), p).stream()
                .anyMatch(c -> c instanceof Command.UseSubtlePlanning)).findFirst().orElseThrow();
        assertInstanceOf(Command.UseSubtlePlanning.class, play(at, me, "Wait. Subtle Planning").decision().command());
    }

    @Test
    void theRetreatCardIsAskedAboutAsABattleBegins() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f && f.step() == BattleStep.START_OF_BATTLE_ABILITIES
                && s.flow().turnOrder().stream().anyMatch(p -> Games.ENGINE.legalCommands(s, p).stream().anyMatch(c -> c instanceof Command.UseRetreatEventCard)));
        PlayerId me = at.whoMayAct();
        assertInstanceOf(Command.UseRetreatEventCard.class, play(at, me, "Retreat").decision().command());
        assertInstanceOf(Command.PassStartOfBattleAbilities.class, play(at, me, "Nothing more").decision().command());
    }

    @Test
    void whichExcessUnitIsLostIsAskedAbout() {
        Games.Position battle = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f && f.step() == BattleStep.START_OF_BATTLE_ABILITIES
                && BattleQuery.unitsInContestedArea(s, f, f.attacker()).stream().map(u -> u.type()).distinct().count() > 1
                && !Games.ENGINE.legalCommands(owingOneUnit(s, f), f.attacker()).isEmpty());
        Frame.BattleFrame frame = (Frame.BattleFrame) battle.state().flow().stack().get(0);
        GameState owed = owingOneUnit(battle.state(), frame);
        UnitId last = BattleQuery.unitsInContestedArea(owed, frame, frame.attacker()).getLast();
        Played p = play(new Games.Position(owed, battle.memories(), battle.commands()), frame.attacker(), last.type().key());
        assertInstanceOf(Command.DestroyExcessUnits.class, p.decision().command());
        assertTrue(p.client().questions.get(0).toString().contains("Which of them are destroyed?"));
    }

    private static GameState owingOneUnit(GameState battle, Frame.BattleFrame frame) {
        return Applier.applyAll(battle, List.of(new Event.BattleStepAdvanced(BattleStep.RESOLVE_RETREATS),
                new Event.ExcessUnitLossPending(frame.order(), BattleSide.ATTACKER, 1)));
    }

    @Test
    void adaptiveStrategyReplacesTheUnseenCard() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame && s.flow().turnOrder().stream()
                .anyMatch(p -> Games.ENGINE.legalCommands(s, p).stream().anyMatch(c -> c instanceof Command.UseAdaptiveStrategy)));
        PlayerId me = at.whoMayAct();
        Played p = play(at, me, "skirmish 1: the better one of the top two");
        assertInstanceOf(Command.UseAdaptiveStrategy.class, p.decision().command());
        GameState drawn = ((ReduceResult.Reduced) Games.ENGINE.reduce(at.state(), p.decision().command())).state();
        Command next = p.seat().decide(new SeatInput(Games.ENGINE.viewFor(drawn, me), Games.ENGINE.legalCommands(drawn, me), p.input().seq() + 1),
                p.memory()).command();
        assertInstanceOf(ReduceResult.Reduced.class, Games.ENGINE.reduce(drawn, next), next.toString());
        assertTrue(next instanceof Command.ChooseAdaptiveStrategyCard, next.toString());
    }

    private static engine.state.PlanetId planetOf(GameState s, Frame.ExecutionFrame f) {
        return s.orders().get(f.revealed().orElseThrow()).planet();
    }
}
