package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.event.Event;
import engine.query.BattleQuery;
import engine.reduce.applier.Applier;
import engine.state.BattleSide;
import engine.state.BattleStep;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.UnitId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code BTL-BG-260}: of the units it must lose, the AI gives up the cheapest and never its hero (bug-reports#7). */
class ExcessUnitsTest {

    @Test
    void theCheapestUnitIsLostAndNotTheHero() {
        for (long seed = 1; seed <= 60; seed++) {
            GameState battle;
            try {
                battle = Games.playUntil(seed, true, ExcessUnitsTest::heroAttacksWithOthers, 4000).state();
            } catch (IllegalStateException stalled) {
                continue;
            }
            if (heroAttacksWithOthers(battle)) {
                check(battle);
                return;
            }
        }
        throw new AssertionError("no hero attacked together with other units, the test proves nothing");
    }

    private static void check(GameState battle) {
        Frame.BattleFrame frame = (Frame.BattleFrame) battle.flow().stack().get(0);
        PlayerId me = frame.attacker();
        GameState state = owingOneUnit(battle, frame);
        SeatInput input = new SeatInput(Games.ENGINE.viewFor(state, me), Games.ENGINE.legalCommands(state, me), 0);

        Command.DestroyExcessUnits chosen = assertInstanceOf(Command.DestroyExcessUnits.class,
                new ReflexBot(me, Games.CATALOG, PolicyProfile.DEFAULT, 1).decide(input, SeatMemory.fresh(me)).command());

        UnitId lost = chosen.units().get(0);
        assertFalse(state.units().get(lost).heroFrom().isPresent());
        Board b = new Board(input.view(), Games.CATALOG);
        assertTrue(BattleQuery.unitsInContestedArea(state, frame, me).stream()
                .filter(u -> state.units().get(u).heroFrom().isEmpty())
                .allMatch(u -> b.strength(u) >= b.strength(lost)));
    }

    private static boolean heroAttacksWithOthers(GameState s) {
        if (!(s.flow().stack().get(0) instanceof Frame.BattleFrame f) || f.step() != BattleStep.START_OF_BATTLE_ABILITIES) {
            return false;
        }
        List<UnitId> units = BattleQuery.unitsInContestedArea(s, f, f.attacker());
        return units.size() > 1 && units.stream().anyMatch(u -> s.units().get(u).heroFrom().isPresent())
                && units.stream().anyMatch(u -> s.units().get(u).heroFrom().isEmpty())
                // Two units over the limit would owe two.
                && !Games.ENGINE.legalCommands(owingOneUnit(s, f), f.attacker()).isEmpty();
    }

    private static GameState owingOneUnit(GameState battle, Frame.BattleFrame frame) {
        return Applier.applyAll(battle, List.of(
                new Event.BattleStepAdvanced(BattleStep.RESOLVE_RETREATS),
                new Event.ExcessUnitLossPending(frame.order(), BattleSide.ATTACKER, 1)));
    }
}
