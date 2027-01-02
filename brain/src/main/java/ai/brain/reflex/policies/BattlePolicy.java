package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.CardDef;
import engine.catalog.UnitDef;
import engine.command.Command;
import engine.state.BattleSide;
import engine.state.CardId;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.Skirmish;
import engine.state.Unit;
import engine.state.UnitId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Battle as a reflex ({@code BTL-BG-010} steps 2–9): a free guard token is always used
 * ({@code BTL-BW-035}), and so is the hero or technology ability that gains most as the battle starts
 * ({@link StartOfBattleWorth}); skirmishes pair our units where we can target and they cannot
 * ({@code GVF-BG-030}…{@code 050}); support goes to the weakest skirmish it can help
 * ({@code GVF-BG-060}); the standard card with the best matching values goes to the skirmish with the
 * most at stake ({@code BTL-BG-170}) — unless no card of ours can turn that skirmish
 * ({@link SkirmishOutlook}), when the card our army needs least is spent there instead — a
 * reinforcement only where its icon matches ({@code BTL-BG-090}), and the deck is played when the
 * hand has nothing ({@code BTL-BG-080});
 * casualty choices lose our cheapest unit and destroy their strongest; retreats go to the safest room.
 */
public final class BattlePolicy implements Policy {

    public static final String NAME = "reflex.battle";

    @Override
    public Optional<Decision> decide(Situation s) {
        Optional<Frame.BattleFrame> frame = s.context().frame(Frame.BattleFrame.class);
        if (frame.isEmpty()) {
            return Optional.empty();
        }
        Frame.BattleFrame battle = frame.get();
        // INST-BW-050: an enemy base becomes an Infested Command Center of ours, at no cost.
        Optional<Command.UseInfestCommandCenterSwap> swap = s.offered(Command.UseInfestCommandCenterSwap.class).stream().findFirst();
        if (swap.isPresent()) {
            return Optional.of(s.decide(swap.get(), NAME));
        }
        return switch (s.cluster()) {
            case BATTLE_START_ABILITIES -> startAbilities(s, battle);
            case BATTLE_ARRANGEMENT -> arrangement(s, battle);
            case BATTLE_SUPPORT -> support(s, battle);
            case BATTLE_CARD_PLACEMENT -> cards(s, battle);
            case BATTLE_RESOLVE -> resolve(s, battle);
            case BATTLE_PENDING_CHOICE -> pending(s, battle);
            case BATTLE_RETREAT -> retreat(s, battle);
            default -> Optional.empty();
        };
    }

    private Optional<Decision> startAbilities(Situation s, Frame.BattleFrame battle) {
        Optional<Command.UseGuardToken> guard = s.offered(Command.UseGuardToken.class).stream().findFirst();
        if (guard.isPresent()) {
            return Optional.of(s.decide(guard.get(), NAME));
        }
        Optional<Candidate> best = s.input().legal().stream().map(c -> new Candidate(c, StartOfBattleWorth.of(s.board(), battle, c)))
                .filter(c -> c.score() > 0).max(Comparator.comparingDouble(Candidate::score));
        if (best.isPresent()) {
            return Optional.of(s.decide(best.get().command(), NAME));
        }
        return s.offered(Command.PassStartOfBattleAbilities.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }

    private Optional<Decision> arrangement(Situation s, Frame.BattleFrame battle) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PairSkirmish c : s.offered(Command.PairSkirmish.class)) {
            UnitDef ours = b.def(c.attackerUnit());
            UnitDef theirs = b.def(c.defenderUnit());
            double score = 0;
            score += b.canTarget(ours, theirs) ? 3 : 0;
            score += b.canTarget(theirs, ours) ? 0 : 3;
            score += b.strength(ours) - 0.5 * b.strength(theirs);
            candidates.add(new Candidate(c, score));
        }
        if (!candidates.isEmpty()) {
            return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
        }
        return s.offered(Command.ConfirmArrangement.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }

    private Optional<Decision> support(Situation s, Frame.BattleFrame battle) {
        Board b = s.board();
        BattleSide side = sideOf(b, battle);
        List<Candidate> candidates = new ArrayList<>();
        for (Command.AssignSupport c : s.offered(Command.AssignSupport.class)) {
            Skirmish sk = battle.skirmishes().get(c.skirmishIndex());
            UnitDef supporter = b.def(c.supportingUnit());
            UnitDef opposingFront = b.def(side == BattleSide.ATTACKER ? sk.defenderUnit() : sk.attackerUnit());
            double score = b.canTarget(supporter, opposingFront) ? supporter.supportValue() * 2 : 0;
            score -= margin(b, battle, side, c.skirmishIndex()); // weakest skirmish first
            candidates.add(new Candidate(c, score));
        }
        if (!candidates.isEmpty()) {
            return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
        }
        return s.offered(Command.ConfirmSupport.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }

    /** Our front-line strength minus theirs in a skirmish, as a cheap "how safe is this" number. */
    private static double margin(Board b, Frame.BattleFrame battle, BattleSide side, int skirmishIndex) {
        Skirmish sk = battle.skirmishes().get(skirmishIndex);
        UnitId ours = side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit();
        UnitId theirs = side == BattleSide.ATTACKER ? sk.defenderUnit() : sk.attackerUnit();
        return b.strength(ours) - b.strength(theirs);
    }

    private Optional<Decision> cards(Situation s, Frame.BattleFrame battle) {
        Board b = s.board();
        BattleSide side = sideOf(b, battle);
        List<Candidate> drawn = new ArrayList<>();
        for (Command.ChooseAdaptiveStrategyCard c : s.offered(Command.ChooseAdaptiveStrategyCard.class)) {
            Skirmish sk = battle.skirmishes().get(c.skirmishIndex());
            drawn.add(new Candidate(c, standardValue(b, c.chosen(), side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit())));
        }
        if (!drawn.isEmpty()) {
            return Optional.of(s.choose(drawn, 0.0, NAME));
        }
        List<Command.PlaceStandardCard> standards = s.offered(Command.PlaceStandardCard.class);
        List<Command.PlaceCombatCardFromDeck> fromDeck = s.offered(Command.PlaceCombatCardFromDeck.class);
        // Fill the skirmish with the most at stake first.
        int best = -1;
        double bestStake = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < battle.skirmishes().size(); i++) {
            Skirmish sk = battle.skirmishes().get(i);
            if (sk.cardsOf(side).standard().isPresent()) {
                continue;
            }
            final int index = i;
            boolean placeable = standards.stream().anyMatch(c -> c.skirmishIndex() == index)
                    || fromDeck.stream().anyMatch(c -> c.skirmishIndex() == index);
            if (!placeable) {
                continue;
            }
            double stake = b.strength(sk.attackerUnit()) + b.strength(sk.defenderUnit());
            if (stake > bestStake) {
                bestStake = stake;
                best = i;
            }
        }
        if (best >= 0) {
            final int index = best;
            Skirmish sk = battle.skirmishes().get(index);
            UnitId front = side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit();
            List<Candidate> candidates = new ArrayList<>();
            if (SkirmishOutlook.hopeless(b, battle, index, side)) {
                // The outcome is settled whatever we play (SkirmishOutlook): spend the card our
                // army has the least use for, keep the ones it will want in a skirmish it can win.
                for (Command.PlaceStandardCard c : standards) {
                    if (c.skirmishIndex() == index) {
                        candidates.add(new Candidate(c, SACRIFICE_BASE - armyWorth(b, c.card())));
                    }
                }
                for (Command.PlaceCombatCardFromDeck c : fromDeck) {
                    if (c.skirmishIndex() == index) {
                        // A blind deck card costs the deck an average card: cheaper than a card our
                        // units match, dearer than one none of them do.
                        candidates.add(new Candidate(c, SACRIFICE_BASE - DECK_CARD_WORTH));
                    }
                }
                if (!candidates.isEmpty()) {
                    return Optional.of(s.choose(candidates, s.profile().temperature().cards(), SACRIFICE));
                }
            }
            for (Command.PlaceStandardCard c : standards) {
                if (c.skirmishIndex() != index) {
                    continue;
                }
                candidates.add(new Candidate(c, standardValue(b, c.card(), front)));
            }
            double bestHand = candidates.stream().mapToDouble(Candidate::score).max().orElse(Double.NEGATIVE_INFINITY);
            for (Command.PlaceCombatCardFromDeck c : fromDeck) {
                if (c.skirmishIndex() == index) {
                    // A blind deck card is worth roughly an average card; play it when the hand is weak.
                    // The better of two (Adaptive Strategy) is a little more than that.
                    Optional<Command> two = adaptive(s.input().legal(), index);
                    candidates.add(new Candidate(two.orElse(c), (bestHand < 4 ? 4.5 : 2.0) + (two.isPresent() ? 1 : 0)));
                }
            }
            if (!candidates.isEmpty()) {
                return Optional.of(s.choose(candidates, s.profile().temperature().cards(), NAME));
            }
        }
        // Reinforcements only where they apply (BTL-BG-090/100), only on a hand-played standard,
        // and never into a skirmish the standard card could not turn either.
        List<Candidate> reinforcements = new ArrayList<>();
        for (Command.PlaceReinforcementCard c : s.offered(Command.PlaceReinforcementCard.class)) {
            Skirmish sk = battle.skirmishes().get(c.skirmishIndex());
            if (sk.cardsOf(side).reinforcement().isPresent() || sk.cardsOf(side).standardFromDeck()
                    || SkirmishOutlook.hopeless(b, battle, c.skirmishIndex(), side)) {
                continue;
            }
            UnitId front = side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit();
            if (reinforcementApplies(b, c.card(), front, sk)) {
                reinforcements.add(new Candidate(c, 1.0));
            }
        }
        if (!reinforcements.isEmpty()) {
            return Optional.of(s.choose(reinforcements, 0.0, NAME));
        }
        return s.offered(Command.ConfirmCardPlacement.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }

    /** Adaptive Strategy's draw for a skirmish, where it is offered: two cards and the choice, in place of one unseen card. */
    public static Optional<Command> adaptive(List<Command> legal, int skirmish) {
        return legal.stream().filter(c -> c instanceof Command.UseAdaptiveStrategy a && a.skirmishIndex() == skirmish).findFirst();
    }

    /** The provider of a card spent on a skirmish it cannot turn. */
    public static final String SACRIFICE = NAME + ".sacrifice";
    /** Sacrifice scores count down from here by the card's worth to our army, so the least useful card ranks first. */
    static final double SACRIFICE_BASE = 20;
    /** What a blind deck card is presumed to be worth to us — between a card none of our units match and one they do. */
    static final double DECK_CARD_WORTH = 9;

    /**
     * What {@code card} is worth to the units we field: its major values plus one if its icons match
     * any unit of ours on the board (the value {@link #standardValue} would give it in a skirmish of
     * that unit's), its minor values if none does. The ordering a hopeless skirmish spends by.
     */
    static double armyWorth(Board b, CardId card) {
        CardDef def = b.catalog().cards().get(card);
        engine.catalog.UnitIconSet icons;
        int major;
        int minor;
        if (def instanceof CardDef.CombatCard.Standard st) {
            icons = st.matchingUnits();
            major = st.majorAttack() + st.majorHealth() + 1;
            minor = st.minorAttack() + st.minorHealth();
        } else if (def instanceof CardDef.TechnologyCard tech
                && tech.outcome() instanceof engine.catalog.TechnologyOutcome.JoinsCombatDeckAsStandard js) {
            icons = js.matchingUnits();
            major = js.majorAttack() + js.majorHealth() + 1;
            minor = js.minorAttack() + js.minorHealth();
        } else {
            return 1;
        }
        for (Unit u : b.state().units().values()) {
            if (u.location() instanceof engine.state.UnitLocation.InArea
                    && engine.query.UnitQuery.controllerOf(u).equals(b.me()) && icons.matches(b.def(u.id()), u)) {
                return major;
            }
        }
        return minor;
    }

    /** {@code BTL-BG-170}: major values if an icon matches the front-line unit, else minor. */
    public static double standardValue(Board b, CardId card, UnitId front) {
        CardDef def = b.catalog().cards().get(card);
        Unit unit = b.state().units().get(front);
        UnitDef frontDef = b.def(front);
        if (def instanceof CardDef.CombatCard.Standard st) {
            boolean matches = st.matchingUnits().matches(frontDef, unit);
            return matches ? st.majorAttack() + st.majorHealth() + 1 : st.minorAttack() + st.minorHealth();
        }
        if (def instanceof CardDef.TechnologyCard tech
                && tech.outcome() instanceof engine.catalog.TechnologyOutcome.JoinsCombatDeckAsStandard js) {
            boolean matches = js.matchingUnits().matches(frontDef, unit);
            return matches ? js.majorAttack() + js.majorHealth() + 1 : js.minorAttack() + js.minorHealth();
        }
        return 1;
    }

    static boolean reinforcementApplies(Board b, CardId card, UnitId front, Skirmish sk) {
        CardDef def = b.catalog().cards().get(card);
        Unit unit = b.state().units().get(front);
        if (def instanceof CardDef.CombatCard.Reinforcement r) {
            if (r.matchingUnits().matches(b.def(front), unit)) {
                return true;
            }
            if (r.matchesSupportUnits()) {
                for (UnitId sup : sk.supportingUnits()) {
                    if (r.matchingUnits().matches(b.def(sup), b.state().units().get(sup))) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (def instanceof CardDef.TechnologyCard tech
                && tech.outcome() instanceof engine.catalog.TechnologyOutcome.JoinsCombatDeckAsReinforcement jr) {
            return jr.matchingUnits().matches(b.def(front), unit);
        }
        return false;
    }

    private Optional<Decision> resolve(Situation s, Frame.BattleFrame battle) {
        List<Candidate> candidates = new ArrayList<>();
        for (Command.ResolveSkirmish c : s.offered(Command.ResolveSkirmish.class)) {
            candidates.add(new Candidate(c, -c.skirmishIndex()));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, 0.0, NAME));
    }

    /** Casualty and target choices: lose our cheapest, destroy their strongest, decline the rest. */
    private Optional<Decision> pending(Situation s, Frame.BattleFrame battle) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command c : s.input().legal()) {
            Optional<UnitId> target = switch (c) {
                case Command.ChooseSkirmishTarget t -> Optional.of(t.target());
                case Command.ChooseSplashCasualty t -> Optional.of(t.target());
                case Command.ChooseEndOfDestroyUnitsCasualty t -> Optional.of(t.target());
                case Command.ChooseForcedDestroyTarget t -> Optional.of(t.target());
                case Command.ChooseStartOfBattleForcedDestroyTarget t -> Optional.of(t.target());
                default -> Optional.empty();
            };
            if (target.isPresent()) {
                Unit u = b.state().units().get(target.get());
                boolean ours = u != null && engine.query.UnitQuery.controllerOf(u).equals(b.me());
                double strength = b.strength(target.get());
                candidates.add(new Candidate(c, 10 + (ours ? -strength : strength)));
            } else if (c instanceof Command.UseRecharge) {
                candidates.add(new Candidate(c, 6));
            } else if (c instanceof Command.WithdrawCloakedUnit w) {
                // KEY-BG-020/030: the unit is destroyed if it does not withdraw.
                candidates.add(new Candidate(c, 6 + refuge(b, battle.planet(), w.destAreaIndex())));
            }
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, 0.0, NAME));
    }

    /** What a unit destroyed by its own retreat costs ({@code BTL-BG-310}), on top of its strength. */
    static final double LOST_IN_RETREAT = 30;

    /**
     * {@code BTL-BG-300}/{@code 310}: first, the destination where the most of the retreating units
     * survive ({@link Board#retreatSurvivors}: a unit the area cannot hold is destroyed, and each
     * costs {@link #LOST_IN_RETREAT}, more than any area is worth, so no point is bought with a unit
     * another destination would keep); then what the survivors take by standing there — an area we
     * do not control yet is worth its {@link Board#standingWorth} (a conquest point, a strategic
     * area), which the retreat gets for free; then a little for staying on the active planet,
     * guarding our own base, or joining our own units. A base area used to outrank everything, so a
     * Wraith retreated onto its full base area instead of the empty conquest point beside it
     * (ui-browser#102).
     */
    private Optional<Decision> retreat(Situation s, Frame.BattleFrame battle) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.Retreat c : s.offered(Command.Retreat.class)) {
            PlanetId planet = c.route().flatMap(r -> b.routePlanets(r).stream()
                    .filter(p -> !p.equals(battle.planet())).findFirst()).orElse(battle.planet());
            int area = c.destAreaIndex();
            List<UnitId> survivors = b.retreatSurvivors(planet, area, c.units());
            double score = 0;
            for (UnitId unit : c.units()) {
                if (!survivors.contains(unit)) {
                    score -= LOST_IN_RETREAT + b.strength(unit);
                }
            }
            if (!survivors.isEmpty()) {
                // Below the gap between a conquest point and a strategic area, so staying never outranks a point.
                score += refuge(b, planet, area) + (planet.equals(battle.planet()) ? 1.5 : 0);
            }
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return excessUnits(s);
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    /** What losing a hero costs on top of its unit's own strength: more than any ordinary unit is worth. */
    private static final double HERO = 10;

    /** {@code BTL-BG-260}: units over the area's limit that cannot retreat are lost, the cheapest first. */
    private Optional<Decision> excessUnits(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.DestroyExcessUnits c : s.offered(Command.DestroyExcessUnits.class)) {
            double loss = c.units().stream().mapToDouble(unit -> b.strength(unit)
                    + (b.state().units().get(unit).heroFrom().isPresent() ? HERO : 0)).sum();
            candidates.add(new Candidate(c, -loss));
        }
        return candidates.isEmpty() ? Optional.empty() : Optional.of(s.choose(candidates, 0.0, NAME));
    }

    /** What an area is worth to a unit that has to leave a battle. */
    private static double refuge(Board b, PlanetId planet, int area) {
        return (b.controls(b.me(), planet, area) ? 0 : b.standingWorth(planet, area))
                + (b.baseIn(planet, area).filter(base -> base.id().owner().equals(b.me())).isPresent() ? 2 : 0)
                + (b.unitsOf(b.me(), planet, area).isEmpty() ? 0 : 1);
    }

    public static BattleSide sideOf(Board b, Frame.BattleFrame battle) {
        return battle.attacker().equals(b.me()) ? BattleSide.ATTACKER : BattleSide.DEFENDER;
    }
}
