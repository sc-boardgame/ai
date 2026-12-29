package ai.brain.reflex.policies;

import ai.brain.board.Board;
import engine.catalog.Ability;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.TechnologyOutcome;
import engine.catalog.UnitDef;
import engine.catalog.UnitIconSet;
import engine.query.CatalogAvailabilityQuery;
import engine.query.SpecialOrderQuery;
import engine.query.UnitQuery;
import engine.rules.CombatValueRules;
import engine.state.BattleSide;
import engine.state.CardId;
import engine.state.Frame;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.Skirmish;
import engine.state.Unit;
import engine.state.UnitId;
import java.util.Optional;
import org.pcollections.TreePVector;

/**
 * Whether the standard card we play can still change a skirmish's outcome. A skirmish is
 * <em>hopeless</em> when even the strongest card in our hand neither destroys the opposing
 * front-line unit nor keeps ours alive against the weakest card the opponent could hold that
 * matches his own front-line unit ({@code BTL-BG-160}, {@code BTL-BG-170}, {@code BTL-BG-200}):
 * the outcome is then the same whatever we play, and the card we play is simply spent. The
 * arithmetic is the engine's — major or minor values by icon match, support only from units that
 * can target the opposing front line ({@code GVF-BG-060}), targeting by combat capability ({@code
 * GVF-BG-020}…{@code 050}), battle-wide, hero and guard-token bonuses, the special Mobilize's attack
 * ({@code SPO-BG-080}) — and the opponent's card is the one hidden term: his standard card is used
 * when the view shows it (face-up, {@code KEY-BG-*}), otherwise his faction's reachable Combat pool
 * less the cards known to be elsewhere, on the assumption that a player holding a card that
 * matches his unit plays it. Our own reinforcements count at their best printed {@code Gain}, an
 * upper bound; his are ignored, which only ever makes a skirmish look better for us than it is.
 */
public final class SkirmishOutlook {

    /** A side's best case from the cards it may play: the highest attack and the highest health. */
    public record Reach(int attack, int health) {
    }

    private static final int GUARD_TOKEN_HEALTH = 2;

    private SkirmishOutlook() {
    }

    /** True when no standard card in our hand changes what {@code skirmishIndex} resolves to. */
    public static boolean hopeless(Board b, Frame.BattleFrame battle, int skirmishIndex, BattleSide side) {
        Skirmish sk = battle.skirmishes().get(skirmishIndex);
        BattleSide other = side == BattleSide.ATTACKER ? BattleSide.DEFENDER : BattleSide.ATTACKER;
        UnitId ourFront = side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit();
        UnitId theirFront = side == BattleSide.ATTACKER ? sk.defenderUnit() : sk.attackerUnit();
        PlayerId opponent = side == BattleSide.ATTACKER ? battle.defender() : battle.attacker();
        UnitDef ours = b.def(ourFront);
        UnitDef theirs = b.def(theirFront);

        Optional<Reach> best = bestFromHand(b, ourFront);
        if (best.isEmpty()) {
            return false; // nothing to choose between: the deck plays for us
        }
        int specialMobilize = SpecialOrderQuery.executesAsSpecial(b.state(), b.catalog(), battle.order(), battle.planet()) ? 1 : 0;
        Reach ourHero = heroGain(b, ourFront);
        Reach theirHero = heroGain(b, theirFront);
        int ourAttack = best.get().attack() + ourHero.attack() + support(b, sk, b.me(), theirs) + bonusAttack(battle, side)
                + (side == BattleSide.ATTACKER ? specialMobilize : 0);
        int ourHealth = best.get().health() + bonusHealth(battle, side, ourHero);

        Reach theirWorst = worstOpposing(b, sk, other, opponent, theirFront);
        int theirAttack = theirWorst.attack() + theirHero.attack() + support(b, sk, opponent, ours) + bonusAttack(battle, other)
                + (other == BattleSide.ATTACKER ? specialMobilize : 0);
        int theirHealth = theirWorst.health() + bonusHealth(battle, other, theirHero);

        boolean canDestroy = canTargetAnything(b, sk, ours, opponent) && ourAttack >= theirHealth;
        boolean willDie = b.canTarget(theirs, ours) && theirAttack >= ourHealth;
        return !canDestroy && willDie;
    }

    /** The best attack and the best health any standard card in our hand gives {@code front}, with our best reinforcement on top. */
    static Optional<Reach> bestFromHand(Board b, UnitId front) {
        Unit unit = b.state().units().get(front);
        UnitDef def = b.def(front);
        int attack = Integer.MIN_VALUE;
        int health = Integer.MIN_VALUE;
        int gainAttack = 0;
        int gainHealth = 0;
        for (CardId id : b.mine().hand()) {
            CardDef card = b.catalog().cards().get(id);
            Optional<Reach> values = standardValues(card, def, unit);
            if (values.isPresent()) {
                attack = Math.max(attack, values.get().attack());
                health = Math.max(health, values.get().health());
            } else if (card instanceof CardDef.CombatCard.Reinforcement r && r.matchingUnits().matches(def, unit)) {
                for (Ability a : r.abilities()) {
                    if (a instanceof Ability.Gain g) {
                        gainAttack = Math.max(gainAttack, g.attackBonus());
                        gainHealth = Math.max(gainHealth, g.healthBonus());
                    }
                }
            }
        }
        return attack == Integer.MIN_VALUE ? Optional.empty() : Optional.of(new Reach(attack + gainAttack, health + gainHealth));
    }

    /** {@code BTL-BG-170}: a standard card's values for {@code front} — major on an icon match, minor otherwise. */
    static Optional<Reach> standardValues(CardDef card, UnitDef front, Unit instance) {
        return switch (card) {
            case CardDef.CombatCard.Standard st -> Optional.of(st.matchingUnits().matches(front, instance)
                    ? new Reach(st.majorAttack(), st.majorHealth()) : new Reach(st.minorAttack(), st.minorHealth()));
            case CardDef.TechnologyCard tech when tech.outcome() instanceof TechnologyOutcome.JoinsCombatDeckAsStandard js ->
                    Optional.of(js.matchingUnits().matches(front, instance)
                            ? new Reach(js.majorAttack(), js.majorHealth()) : new Reach(js.minorAttack(), js.minorHealth()));
            case null, default -> Optional.empty();
        };
    }

    /**
     * The weakest the opponent's front line can be: his standard card's own values when the view
     * shows it, else the lowest attack and the lowest health among the cards of his faction's pool
     * that he could still hold and that match his unit — or, if none matches, among all of them.
     */
    static Reach worstOpposing(Board b, Skirmish sk, BattleSide theirSide, PlayerId opponent, UnitId theirFront) {
        Unit unit = b.state().units().get(theirFront);
        UnitDef def = b.def(theirFront);
        Optional<CardId> shown = sk.cardsOf(theirSide).standard();
        if (shown.isPresent()) {
            Optional<Reach> exact = standardValues(b.catalog().cards().get(shown.get()), def, unit);
            if (exact.isPresent()) {
                return exact.get();
            }
        }
        Player p = b.player(opponent);
        int matchingAttack = Integer.MAX_VALUE;
        int matchingHealth = Integer.MAX_VALUE;
        int anyAttack = Integer.MAX_VALUE;
        int anyHealth = Integer.MAX_VALUE;
        for (CardId id : b.catalog().factionCardPool().getOrDefault(p.faction(), TreePVector.empty())) {
            CardDef card = b.catalog().cards().get(id);
            if (card == null || !CatalogAvailabilityQuery.isReachable(b.state(), card)
                    || p.technologyDeck().contains(id) || p.discardPile().contains(id) || p.playAreaTechnologies().contains(id)) {
                continue;
            }
            Optional<Reach> values = standardValues(card, def, unit);
            if (values.isEmpty()) {
                continue;
            }
            UnitIconSet icons = card instanceof CardDef.CombatCard.Standard st ? st.matchingUnits()
                    : ((TechnologyOutcome.JoinsCombatDeckAsStandard) ((CardDef.TechnologyCard) card).outcome()).matchingUnits();
            if (icons.matches(def, unit)) {
                matchingAttack = Math.min(matchingAttack, values.get().attack());
                matchingHealth = Math.min(matchingHealth, values.get().health());
            }
            anyAttack = Math.min(anyAttack, values.get().attack());
            anyHealth = Math.min(anyHealth, values.get().health());
        }
        if (matchingAttack != Integer.MAX_VALUE) {
            return new Reach(matchingAttack, matchingHealth);
        }
        return anyAttack == Integer.MAX_VALUE ? new Reach(0, 0) : new Reach(anyAttack, anyHealth);
    }

    /** {@code GVF-BG-060}: the support {@code controller}'s supporting units add against a front line of {@code opposingFront}'s type. */
    static int support(Board b, Skirmish sk, PlayerId controller, UnitDef opposingFront) {
        int total = 0;
        for (UnitId id : sk.supportingUnits()) {
            Unit u = b.state().units().get(id);
            if (u != null && UnitQuery.controllerOf(u).equals(controller) && b.canTarget(b.def(id), opposingFront)) {
                total += b.def(id).supportValue();
            }
        }
        return total;
    }

    /** {@code GVF-BG-030}…{@code 050}: whether {@code ours} can destroy anything of {@code opponent}'s in the skirmish. */
    private static boolean canTargetAnything(Board b, Skirmish sk, UnitDef ours, PlayerId opponent) {
        UnitDef theirFront = b.def(sk.attackerUnit().owner().equals(opponent) ? sk.attackerUnit() : sk.defenderUnit());
        if (b.canTarget(ours, theirFront)) {
            return true;
        }
        for (UnitId id : sk.supportingUnits()) {
            Unit u = b.state().units().get(id);
            if (u != null && UnitQuery.controllerOf(u).equals(opponent) && b.canTarget(ours, b.def(id))) {
                return true;
            }
        }
        return false;
    }

    /** {@code HERO-BW-030}: what a hero's own card gives him while he is the front-line unit. */
    private static Reach heroGain(Board b, UnitId front) {
        return heroGain(b.catalog(), b.state().units().get(front));
    }

    static Reach heroGain(Catalog catalog, Unit front) {
        int attack = 0;
        int health = 0;
        for (Ability ability : CombatValueRules.heroAbilities(catalog, front)) {
            if (ability instanceof Ability.Gain gain) {
                attack += gain.attackBonus();
                health += gain.healthBonus();
            }
        }
        return new Reach(attack, health);
    }

    private static int bonusAttack(Frame.BattleFrame battle, BattleSide side) {
        int bonus = 0;
        Ability.GrantsBattleWideBonus wide = battle.battleWideBonus().get(side);
        Ability.GrantsBattleWideBonus hero = battle.heroBattleWideBonus().get(side);
        bonus += wide == null ? 0 : wide.attackBonus();
        bonus += hero == null ? 0 : hero.attackBonus();
        return bonus;
    }

    /** {@code DEF-BW-060}: a guard token's +2 doesn't add to other health bonuses, the higher one counts. */
    private static int bonusHealth(Frame.BattleFrame battle, BattleSide side, Reach heroGain) {
        int bonus = heroGain.health();
        Ability.GrantsBattleWideBonus wide = battle.battleWideBonus().get(side);
        Ability.GrantsBattleWideBonus hero = battle.heroBattleWideBonus().get(side);
        bonus += wide == null ? 0 : wide.healthBonus();
        bonus += hero == null ? 0 : hero.healthBonus();
        return battle.guardTokenHealthBonus().contains(side) ? Math.max(bonus, GUARD_TOKEN_HEALTH) : bonus;
    }
}
