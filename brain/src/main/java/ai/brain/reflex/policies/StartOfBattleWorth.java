package ai.brain.reflex.policies;

import ai.brain.board.Board;
import engine.catalog.Ability;
import engine.catalog.AbilityTiming;
import engine.catalog.CardDef;
import engine.catalog.TechnologyOutcome;
import engine.command.Command;
import engine.query.BattleQuery;
import engine.query.UnitPredicateQuery;
import engine.rules.CombatValueRules;
import engine.state.CardId;
import engine.state.Frame;
import engine.state.PlayerId;
import engine.state.UnitId;
import java.util.List;

/**
 * What a hero or a technology in play is worth as the battle begins, on the scale of
 * {@link Board#strength(UnitId)}. Each side may use one such ability per battle ({@code BTL-BG-030}),
 * attacker and defender alike. An ability that would do nothing in this battle is worth nothing.
 */
final class StartOfBattleWorth {

    /** A Combat card drawn just before the cards are played. */
    private static final double CARD = 1;
    /** A worker destroyed for Consume, and how many a player of few workers keeps, idle or at work. */
    private static final double WORKER = 1.5;
    private static final int WORKERS_KEPT = 5;
    /** Units given to Consume are missing in this very battle, on top of what they are worth. */
    private static final double MISSING_IN_BATTLE = 1;
    /** What share of a cloaked unit a Detector wins: the unit could otherwise withdraw when it is destroyed ({@code KEY-BG-020}). */
    private static final double DETECTED = 0.5;
    /** Scanner Sweep has to be researched again. */
    private static final double CARD_RETURNED = 2;

    private StartOfBattleWorth() {
    }

    static double of(Board b, Frame.BattleFrame battle, Command c) {
        return switch (c) {
            case Command.UseHeroStartOfBattleAbility x ->
                    worth(b, battle, CombatValueRules.heroAbilities(b.catalog(), b.state().units().get(x.hero())));
            case Command.UseStartOfBattleAbility x -> worth(b, battle, abilities(b, x.ability()));
            case Command.UseConsume x -> consume(b, x);
            default -> 0;
        };
    }

    private static double worth(Board b, Frame.BattleFrame battle, List<Ability> abilities) {
        return abilities.stream().mapToDouble(a -> switch (a) {
            case Ability.ForcesOpponentToDestroyMatchingUnit f when f.timing() == AbilityTiming.START_OF_BATTLE -> forcedLoss(b, battle, f);
            case Ability.DrawsCombatCardsIfUnitPresent d -> d.cardsDrawn() * CARD;
            case Ability.GrantsBattleWideDetectorForCost d -> detection(b, battle) - d.cost().mineral() - d.cost().gas();
            case Ability.GrantsBattleWideDetectorForCardReturn _ -> detection(b, battle) - CARD_RETURNED;
            default -> 0;
        }).sum();
    }

    /** The opponent chooses, so it is the weakest unit the ability can take; heroes are immune ({@code HERO-BW-070}). */
    private static double forcedLoss(Board b, Frame.BattleFrame battle, Ability.ForcesOpponentToDestroyMatchingUnit f) {
        return BattleQuery.unitsInContestedArea(b.state(), battle, opponent(b, battle)).stream()
                .filter(u -> UnitPredicateQuery.matches(b.state(), b.catalog(), battle, b.me(), u, f.predicate()))
                .mapToDouble(b::strength).min().orElse(0);
    }

    /** His units that are always cloaked, unless one of ours detects them anyway. */
    private static double detection(Board b, Frame.BattleFrame battle) {
        boolean detected = BattleQuery.unitsInContestedArea(b.state(), battle, b.me()).stream()
                .anyMatch(u -> b.def(u).abilities().stream().anyMatch(Ability.GrantsDetector.class::isInstance));
        return detected ? 0 : DETECTED * BattleQuery.unitsInContestedArea(b.state(), battle, opponent(b, battle)).stream()
                .filter(u -> b.def(u).abilities().stream().anyMatch(Ability.GrantsCloaking.class::isInstance))
                .mapToDouble(b::strength).sum();
    }

    private static double consume(Board b, Command.UseConsume c) {
        int drawn = abilities(b, c.ability()).stream()
                .mapToInt(a -> a instanceof Ability.DestroyForCombatCards d ? d.cardsDrawn() : 0).sum();
        int workers = b.mine().workerPool().available() + b.mine().workerPool().unavailable() + b.workersAtWork();
        double price = c.unitToDestroy().map(u -> b.strength(u) + MISSING_IN_BATTLE)
                .orElse(workers > WORKERS_KEPT ? WORKER : Double.POSITIVE_INFINITY);
        return drawn * CARD - price;
    }

    private static List<Ability> abilities(Board b, CardId card) {
        return b.catalog().cards().get(card) instanceof CardDef.TechnologyCard t
                && t.outcome() instanceof TechnologyOutcome.PermanentPlayAreaEffect effect ? effect.abilities() : List.of();
    }

    private static PlayerId opponent(Board b, Frame.BattleFrame battle) {
        return battle.attacker().equals(b.me()) ? battle.defender() : battle.attacker();
    }
}
