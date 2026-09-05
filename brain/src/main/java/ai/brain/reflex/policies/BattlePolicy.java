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
import java.util.List;
import java.util.Optional;

/**
 * Battle as a reflex ({@code BTL-BG-010} steps 2–9): a free guard token is always used
 * ({@code BTL-BW-035}); skirmishes pair our units where we can target and they cannot
 * ({@code GVF-BG-030}…{@code 050}); support goes to the weakest skirmish it can help
 * ({@code GVF-BG-060}); the standard card with the best matching values goes to the skirmish with the
 * most at stake ({@code BTL-BG-170}), a reinforcement only where its icon matches
 * ({@code BTL-BG-090}), and the deck is played when the hand has nothing ({@code BTL-BG-080});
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
        return switch (s.cluster()) {
            case BATTLE_START_ABILITIES -> startAbilities(s);
            case BATTLE_ARRANGEMENT -> arrangement(s, battle);
            case BATTLE_SUPPORT -> support(s, battle);
            case BATTLE_CARD_PLACEMENT -> cards(s, battle);
            case BATTLE_RESOLVE -> resolve(s, battle);
            case BATTLE_PENDING_CHOICE -> pending(s);
            case BATTLE_RETREAT -> retreat(s, battle);
            default -> Optional.empty();
        };
    }

    private Optional<Decision> startAbilities(Situation s) {
        Optional<Command.UseGuardToken> guard = s.offered(Command.UseGuardToken.class).stream().findFirst();
        if (guard.isPresent()) {
            return Optional.of(s.decide(guard.get(), NAME));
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
                    candidates.add(new Candidate(c, bestHand < 4 ? 4.5 : 2.0));
                }
            }
            if (!candidates.isEmpty()) {
                return Optional.of(s.choose(candidates, s.profile().temperature().cards(), NAME));
            }
        }
        // Reinforcements only where they apply (BTL-BG-090/100) and only on a hand-played standard.
        List<Candidate> reinforcements = new ArrayList<>();
        for (Command.PlaceReinforcementCard c : s.offered(Command.PlaceReinforcementCard.class)) {
            Skirmish sk = battle.skirmishes().get(c.skirmishIndex());
            if (sk.cardsOf(side).reinforcement().isPresent() || sk.cardsOf(side).standardFromDeck()) {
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
    private Optional<Decision> pending(Situation s) {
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
            }
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, 0.0, NAME));
    }

    /** {@code BTL-BG-300}/{@code 310}: the destination with our base, then own units, then room. */
    private Optional<Decision> retreat(Situation s, Frame.BattleFrame battle) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.Retreat c : s.offered(Command.Retreat.class)) {
            PlanetId planet = c.route().flatMap(r -> b.routePlanets(r).stream()
                    .filter(p -> !p.equals(battle.planet())).findFirst()).orElse(battle.planet());
            double score = 0;
            score += b.baseIn(planet, c.destAreaIndex()).filter(base -> base.id().owner().equals(b.me())).isPresent() ? 6 : 0;
            score += b.unitsOf(b.me(), planet, c.destAreaIndex()).isEmpty() ? 0 : 3;
            score += planet.equals(battle.planet()) ? 2 : 0;
            int room = b.area(planet, c.destAreaIndex()).unitLimit() - b.unitsIn(planet, c.destAreaIndex()).size();
            score += Math.min(room, c.units().size());
            score -= b.enemyUnitsIn(planet, c.destAreaIndex()).size() * 5;
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    public static BattleSide sideOf(Board b, Frame.BattleFrame battle) {
        return battle.attacker().equals(b.me()) ? BattleSide.ATTACKER : BattleSide.DEFENDER;
    }
}
