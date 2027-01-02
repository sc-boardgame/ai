package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Edits;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import engine.ReduceResult;
import engine.catalog.CatalogFixtures;
import engine.catalog.UnitType;
import engine.command.Command;
import engine.query.BattleQuery;
import engine.query.UnitQuery;
import engine.state.BattleSide;
import engine.state.BattleStep;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.UnitId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What a hero or a technology can do as a battle starts is done when it helps: declining was the answer to each of these once. */
class StartOfBattleTest {

    private static Games.Position zeratulAgainst(BattleSide side, UnitType type) {
        Games.Position p = begun(side, type);
        return Edits.withZeratulInBattle(p, me(battle(p.state()).orElseThrow(), side));
    }

    private static Games.Position begun(BattleSide side, UnitType type) {
        return begun(side, type, 0);
    }

    /** A battle just begun where this side decides, has so many idle workers, and faces units of this type only. */
    private static Games.Position begun(BattleSide side, UnitType type, int idle) {
        for (long seed = 1; seed < 200; seed++) {
            Games.Position p = Games.playUntil(seed, true, s -> battle(s).filter(f -> f.step() == BattleStep.START_OF_BATTLE_ABILITIES
                    && f.awaiting().equals(Optional.of(side)) && s.players().get(me(f, side)).workerPool().available() >= idle
                    && enemies(s, f, side).stream().allMatch(u -> Games.CATALOG.units().get(u.type()).type() == type)
                    && enemies(s, f, side).stream().noneMatch(u -> UnitQuery.isHero(s.units().get(u)))).isPresent());
            if (battle(p.state()).isPresent()) {
                return p;
            }
        }
        throw new AssertionError("no such position");
    }

    private static Optional<Frame.BattleFrame> battle(GameState s) {
        return s.flow().stack().get(0) instanceof Frame.BattleFrame f ? Optional.of(f) : Optional.empty();
    }

    private static PlayerId me(Frame.BattleFrame f, BattleSide side) {
        return side == BattleSide.ATTACKER ? f.attacker() : f.defender();
    }

    private static List<UnitId> enemies(GameState s, Frame.BattleFrame f, BattleSide side) {
        return BattleQuery.unitsInContestedArea(s, f, side == BattleSide.ATTACKER ? f.defender() : f.attacker());
    }

    private static Command byRule(Games.Position p, PlayerId me) {
        return new ReflexBot(me, Games.CATALOG, PolicyProfile.DEFAULT, 1).decide(p.inputFor(me), p.memories().get(me)).command();
    }

    private static Games.Position after(Games.Position p, Command c) {
        return new Games.Position(assertInstanceOf(ReduceResult.Reduced.class, Games.ENGINE.reduce(p.state(), c)).state(), p.memories(), p.commands() + 1);
    }

    @ParameterizedTest
    @EnumSource(BattleSide.class)
    void zeratulCostsTheEnemyAGroundUnitInAttackAndInDefence(BattleSide side) {
        Games.Position p = zeratulAgainst(side, UnitType.GROUND);
        Frame.BattleFrame f = battle(p.state()).orElseThrow();
        List<UnitId> before = enemies(p.state(), f, side);
        Command used = byRule(p, me(f, side));
        assertInstanceOf(Command.UseHeroStartOfBattleAbility.class, used);
        Games.Position chosen = after(p, used);
        PlayerId enemy = me(f, side == BattleSide.ATTACKER ? BattleSide.DEFENDER : BattleSide.ATTACKER);
        Command loss = byRule(chosen, enemy);
        UnitId lost = assertInstanceOf(Command.ChooseStartOfBattleForcedDestroyTarget.class, loss).target();
        List<UnitId> left = enemies(after(chosen, loss).state(), f, side);
        assertEquals(before.size() - 1, left.size());
        assertFalse(left.contains(lost));
    }

    @Test
    void zeratulIsNotUsedOnFlyers() {
        Games.Position p = zeratulAgainst(BattleSide.ATTACKER, UnitType.FLYING);
        assertInstanceOf(Command.PassStartOfBattleAbilities.class, byRule(p, battle(p.state()).orElseThrow().attacker()));
    }

    @Test
    void inWholeGamesEachIsUsedWheneverItIsWorthSomething() {
        List<Command> used = new ArrayList<>();
        for (long seed = 1; seed <= 100; seed++) {
            Games.playUntil(seed, seed % 2 == 0, _ -> false, Integer.MAX_VALUE, (state, _, input, _, d) -> {
                List<Command> offered = input.legal().stream()
                        .filter(c -> c instanceof Command.UseStartOfBattleAbility
                        || c instanceof Command.UseConsume || c instanceof Command.UseHeroStartOfBattleAbility).toList();
                if (offered.isEmpty() || d.command() instanceof Command.UseGuardToken) {
                    return;
                }
                Board b = new Board(input.view(), Games.CATALOG);
                Frame.BattleFrame f = battle(state).orElseThrow();
                boolean helps = offered.stream().anyMatch(c -> StartOfBattleWorth.of(b, f, c) > 0);
                assertEquals(helps, !(d.command() instanceof Command.PassStartOfBattleAbilities), d.command().toString());
                Stream.of(d.command()).filter(offered::contains).forEach(used::add);
            });
        }
        assertTrue(used.stream().anyMatch(Command.UseStartOfBattleAbility.class::isInstance), "no game used a technology");
    }

    @Test
    void consumeTakesAWorkerRatherThanAUnit() {
        Games.Position begun = begun(BattleSide.ATTACKER, UnitType.GROUND, 1);
        PlayerId me = battle(begun.state()).orElseThrow().attacker();
        Games.Position p = Edits.withUnitInBattle(Edits.withTechnologyInPlay(begun, me, "Consume"), me, CatalogFixtures.ZERG_DEFILER);
        assertEquals(Optional.empty(), assertInstanceOf(Command.UseConsume.class, byRule(p, me)).unitToDestroy());
    }

    @Test
    void scannerSweepIsKeptForCloakedUnits() {
        Games.Position begun = begun(BattleSide.ATTACKER, UnitType.GROUND);
        Frame.BattleFrame f = battle(begun.state()).orElseThrow();
        Games.Position p = Edits.withTechnologyInPlay(begun, f.attacker(), "Scanner Sweep");
        assertInstanceOf(Command.PassStartOfBattleAbilities.class, byRule(p, f.attacker()));
        for (int i = 0; i < 2; i++) {
            p = Edits.withUnitInBattle(p, f.defender(), CatalogFixtures.PROTOSS_DARK_TEMPLAR);
        }
        assertInstanceOf(Command.UseStartOfBattleAbility.class, byRule(p, f.attacker()));
    }
}
