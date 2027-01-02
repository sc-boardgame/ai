package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.CommandKinds;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.CardDef;
import engine.catalog.EventCardDef;
import engine.catalog.EventCardEffect;
import engine.catalog.LeadershipCardDef;
import engine.catalog.ResourceType;
import engine.catalog.UnitGift;
import engine.catalog.UnitGiftOption;
import engine.command.Command;
import engine.command.EventCardResolution;
import engine.query.EventCardTurnQuery;
import engine.query.ResourcePaymentQuery;
import engine.query.UnitQuery;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.ResourceCard;
import engine.state.ResourceCardId;
import engine.state.Unit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.pcollections.HashTreePSet;

/**
 * Regrouping's decisions ({@code REGR-BG-140}…{@code 180}): play the Event card whose printed
 * effect is worth most for us, resolved toward our own base planets and opponents' resources;
 * discard the weakest Combat cards down to the hand limit (a composed command — the engine offers
 * one canonical subset, {@code docs/architecture.md §6.2}); resolve a Stage III Leadership card's
 * own decision toward what we hold and against what opponents hold ({@code LEAD-BW-050}); take the
 * rest by their defaults.
 */
public final class RegroupingPolicy implements Policy {

    public static final String NAME = "reflex.regrouping";

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case REGROUPING_PLAY_EVENT_CARD -> eventCards(s);
            case SETUP_CHOOSE_EVENT_CARDS -> scenarioCards(s);
            case DISCARD_TO_HAND_LIMIT -> discard(s);
            case REGROUPING_LEADERSHIP_EFFECT -> leadershipEffect(s);
            case REGROUPING_STRATEGY_CHOICE -> strategy(s);
            case REGROUPING_CHOICE -> owedTokens(s);
            default -> Optional.empty();
        };
    }

    /**
     * The active Strategy card's offer as the phase opens. All three are worth taking: Industrial
     * Strategy's workers come home in this very phase, Progressive Strategy's card is free, and
     * Specialized Strategy brings back our best cards.
     */
    private Optional<Decision> strategy(Situation s) {
        Optional<Command> best = s.offered(Command.UseSpecializedStrategy.class).stream().findFirst()
                .map(c -> (Command) recoveries(s.board(), c).get(0))
                .or(() -> s.input().legal().stream().filter(c -> !(c instanceof Command.DeclineStrategyChoice)
                        && CommandKinds.preferenceOf(c) == CommandKinds.Preference.ACT).findFirst());
        return best.map(c -> s.decide(c, NAME));
    }

    /** How many of the best cards Specialized Strategy chooses among. */
    private static final int RECOVERABLE = 8;

    /**
     * What Specialized Strategy can bring back, the most valuable first. The engine offers one
     * canonical choice; ours are composed from the discard pile and that choice, because the view
     * does not show what is left in our own deck.
     */
    public static List<Command.UseSpecializedStrategy> recoveries(Board b, Command.UseSpecializedStrategy offered) {
        Set<CardId> known = new LinkedHashSet<>(b.mine().discardPile());
        known.addAll(offered.cards());
        List<CardId> best = known.stream().sorted(Comparator.comparingDouble((CardId id) -> -handValue(b, id))
                .thenComparingInt(CardId::index)).limit(RECOVERABLE).toList();
        List<List<CardId>> picked = List.of(List.of());
        for (int n = 0; n < offered.cards().size(); n++) {
            List<List<CardId>> next = new ArrayList<>();
            for (List<CardId> p : picked) {
                for (CardId id : best.subList(p.isEmpty() ? 0 : best.indexOf(p.get(p.size() - 1)) + 1, best.size())) {
                    List<CardId> more = new ArrayList<>(p);
                    more.add(id);
                    next.add(more);
                }
            }
            picked = next;
        }
        return picked.stream().sorted(Comparator.comparingDouble((List<CardId> p) -> -p.stream().mapToDouble(id -> handValue(b, id)).sum()))
                .map(p -> new Command.UseSpecializedStrategy(offered.player(), offered.card(), HashTreePSet.from(p))).toList();
    }

    /**
     * Survival's resource tokens in place of conquest points ({@code VAR-BW-200}): split them so that
     * minerals and gas come out even, counting what our Resource cards and tokens already give.
     */
    private Optional<Decision> owedTokens(Situation s) {
        Board b = s.board();
        Map<ResourceType, Integer> have = new EnumMap<>(ResourceType.class);
        b.mine().resourceTokens().forEach((type, n) -> have.merge(type, n, Integer::sum));
        for (ResourceCardId card : ResourcePaymentQuery.availableResourceCards(b.state(), b.catalog(), b.me())) {
            ResourcePaymentQuery.typeOf(b.state(), b.catalog(), card).ifPresent(type -> have.merge(type,
                    ResourcePaymentQuery.capacityOf(b.state(), b.catalog(), card).orElse(0), Integer::sum));
        }
        int gap = have.getOrDefault(ResourceType.MINERAL, 0) - have.getOrDefault(ResourceType.GAS, 0);
        return s.offered(Command.TakeOwedResourceTokens.class).stream()
                .min(Comparator.comparingInt(c -> Math.abs(gap + c.tokens().getOrDefault(ResourceType.MINERAL, 0)
                        - c.tokens().getOrDefault(ResourceType.GAS, 0))))
                .map(c -> s.decide(c, NAME));
    }

    /** {@code SCEN-BW-410}: the cards worth most, all chosen for a game of five rounds. */
    private Optional<Decision> scenarioCards(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = s.offered(Command.ChooseScenarioEventCards.class).stream()
                .map(c -> new Candidate(c, c.cards().stream().mapToDouble(id -> cardValue(b, id)).sum())).toList();
        return candidates.isEmpty() ? Optional.empty()
                : Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    private Optional<Decision> eventCards(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PlayEventCard c : s.offered(Command.PlayEventCard.class)) {
            double score = 0;
            for (EventCardId id : c.cards()) {
                score += cardValue(b, id);
            }
            score += resolutionValue(b, c.resolutions());
            candidates.add(new Candidate(c, score));
        }
        for (Command.ResolveDrawnEventCard c : s.offered(Command.ResolveDrawnEventCard.class)) {
            candidates.add(new Candidate(c, cardValue(b, c.card()) + resolutionValue(b, c.resolutions())));
        }
        double best = candidates.stream().mapToDouble(Candidate::score).max().orElse(Double.NEGATIVE_INFINITY);
        Optional<Command.DeclineEventCards> decline = s.offered(Command.DeclineEventCards.class).stream().findFirst();
        if (decline.isPresent() && best <= 0) {
            return Optional.of(s.decide(decline.get(), NAME));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    /** A static worth per printed effect; mandatory cards are only ever offered alone. */
    static double cardValue(Board b, EventCardId id) {
        EventCardDef def = b.catalog().eventCards().get(id);
        if (def == null) {
            return 1;
        }
        double value = 0.5;
        for (EventCardEffect effect : def.effects()) {
            value += switch (effect) {
                case EventCardEffect.GainUnits e -> 6;
                case EventCardEffect.GainUnitsOrTransports e -> 5;
                case EventCardEffect.GrantsTechnology e -> 5;
                case EventCardEffect.GrantsBuildingOrModule e -> 6;
                case EventCardEffect.GrantsConquestPointAndReshufflesIntoDeck e -> 7;
                case EventCardEffect.OffersConquestPointOrExecutesAnotherEventCard e -> 6;
                case EventCardEffect.GrantsWorkersAndOptionallyUndepletesArea e -> 4;
                case EventCardEffect.GrantsBonusOrderAtPlanningPhaseOpen e -> 5;
                case EventCardEffect.GrantsBonusOrderAtPlanningPhaseClose e -> 5;
                case EventCardEffect.IncreasesCombatCardHandLimit e -> 4;
                case EventCardEffect.GrantsBonusCombatCardDrawWhenStartingBattle e -> 3;
                case EventCardEffect.GrantsBonusCombatCardDrawWhenBattledAgainst e -> 3;
                case EventCardEffect.IncreasesEventCardsExecutedPerRegroupingPhase e -> 3;
                case EventCardEffect.OffersDrawTwoChooseOneFromDeck e -> 3;
                case EventCardEffect.OffersConquestPointForResourceCostAtRegroupingOpen e -> 4;
                case EventCardEffect.OffersEventCardDrawAtRegroupingOpen e -> 3;
                case EventCardEffect.OffersCombatCardRecoveryAtRegroupingOpen e -> 3;
                case EventCardEffect.IgnoresResearchModuleCapForSpecialOrders e -> 2;
                case EventCardEffect.DepleteAreas e -> 3;
                case EventCardEffect.RelocatesOrGrantsTransports e -> 3;
                case EventCardEffect.DestroysTransportsOnChosenRoute e -> 2;
                case EventCardEffect.SwapsZAxisRouteEndpoints e -> 1;
                case EventCardEffect.RelocatesUpToNUnitsToAnyPlanet e -> 2;
                case EventCardEffect.AllowsWorkersRecalledBeforeOrderExecution e -> 3;
                case EventCardEffect.DiscardsOpponentsEventCard e -> 2;
                case EventCardEffect.StealsAndExecutesOpponentsEventCard e -> 4;
                case EventCardEffect.DrawsAndExecutesTopEventCard e -> 3;
                case EventCardEffect.ExecutesRevealedSpecialOrderOutsidePool e -> 3;
                case EventCardEffect.GrantsResourceTokensThenOffersFreeRaceTechnology e -> 6;
                case EventCardEffect.DefersOwnLeadershipChoiceUntilOthersReveal e -> 2;
                case EventCardEffect.GrantsBattleAbilities e -> 3;
                case EventCardEffect.ExecutesDefendOrder e -> 3;
                case EventCardEffect.ExecutesUnusedStageIILeadershipCard e -> 5;
            };
        }
        return value;
    }

    /** How well a concrete resolution serves us: units onto our base planets, depletion onto opponents. */
    static double resolutionValue(Board b, Map<EventCardId, EventCardResolution> resolutions) {
        double value = 0;
        for (Map.Entry<EventCardId, EventCardResolution> r : resolutions.entrySet()) {
            value += switch (r.getValue()) {
                case EventCardResolution.GainUnitsChoice g ->
                        b.areaValue(g.planet(), g.areaIndex()) * 0.3
                                + (b.baseOf(b.me(), g.planet()).isPresent() ? 2 : 0)
                                - b.enemyUnitsIn(g.planet(), g.areaIndex()).size() * 3
                                - replaced(b, r.getKey(), g);
                case EventCardResolution.DepleteAreasChoice d -> {
                    double v = 0;
                    for (ResourceCardId.AreaResourceCardId area : d.areas()) {
                        ResourceCard card = b.state().resourceCards().get(area);
                        boolean ours = card != null && card.owner().filter(b.me()::equals).isPresent();
                        v += ours ? -4 : 2;
                    }
                    yield v;
                }
                case EventCardResolution.RelocateUnitsChoice rel ->
                        b.areaValue(rel.planet(), rel.areaIndex()) * 0.2 - b.enemyUnitsIn(rel.planet(), rel.areaIndex()).size();
                case EventCardResolution.PurchaseTechnologyChoice p -> 1;
                case EventCardResolution.PurchaseBuildingOrModuleChoice p -> 1;
                case EventCardResolution.GainConquestPointChoice g -> 3;
                // Fortified Position: the guard token is worth most on a valuable area of ours under threat.
                case EventCardResolution.DefendOrderChoice d ->
                        b.areaValue(d.planet(), d.areaIndex()) * 0.2
                                + (b.enemyUnitsOn(d.planet()).isEmpty() ? 0 : 2)
                                + (b.baseOf(b.me(), d.planet()).isPresent() ? 1 : 0);
                // Inspiring Leadership: a hero card brings a unit; placements count like any gained unit.
                case EventCardResolution.ExecuteLeadershipCardChoice x -> {
                    LeadershipCardDef def = b.catalog().leadershipCards().get(x.card());
                    double v = def != null && def.heroTrait() ? 2 : 1;
                    for (EventCardResolution.ExecuteLeadershipCardChoice.Placement pl : x.placements()) {
                        v += b.areaValue(pl.planet(), pl.areaIndex()) * 0.2
                                - b.enemyUnitsIn(pl.planet(), pl.areaIndex()).size() * 2
                                - (pl.destroyedForFigure().isPresent() ? 1 : 0);
                    }
                    yield v;
                }
                default -> 0;
            };
        }
        return value;
    }

    /** What our own units destroyed for the gift take away from it ({@code UNIT-BG-090}): everything, if it only makes up for them. */
    private static double replaced(Board b, EventCardId card, EventCardResolution.GainUnitsChoice g) {
        if (g.destroyed().isEmpty()) {
            return 0;
        }
        List<UnitGiftOption> options = b.catalog().eventCards().get(card).effects().stream().flatMap(e -> switch (e) {
            case EventCardEffect.GainUnits u -> u.options().stream();
            case EventCardEffect.GainUnitsOrTransports u -> u.unitOptions().stream();
            default -> Stream.<UnitGiftOption>empty();
        }).toList();
        int gained = options.get(g.optionIndex()).units().stream().mapToInt(UnitGift::count).sum();
        return g.destroyed().size() >= gained ? 100 : g.destroyed().stream().mapToDouble(b::strength).sum();
    }

    /**
     * {@code REGR-BG-180}: compose the discard ourselves — the cards with the lowest best-case
     * values, keeping reinforcements over weak standards — exactly as many as the canonical offer.
     */
    private Optional<Decision> discard(Situation s) {
        Board b = s.board();
        Optional<Command.DiscardCombatCards> canonical = s.offered(Command.DiscardCombatCards.class).stream().findFirst();
        if (canonical.isEmpty()) {
            return Optional.empty();
        }
        int limit = EventCardTurnQuery.combatCardHandLimit(b.state(), b.catalog(), b.me());
        int toDiscard = Math.max(canonical.get().cards().size(), b.mine().hand().size() - limit);
        List<CardId> hand = new ArrayList<>(b.mine().hand());
        hand.sort(Comparator.comparingDouble((CardId id) -> handValue(b, id)).thenComparingInt(CardId::index));
        Set<CardId> cards = new LinkedHashSet<>(hand.subList(0, Math.min(toDiscard, hand.size())));
        Command composed = new Command.DiscardCombatCards(b.me(), cards);
        return Optional.of(s.decide(composed, NAME, List.of(new Candidate(composed, 1.0), new Candidate(canonical.get(), 0.0))));
    }

    /** A hand card's worth regardless of match-ups: best printed values, techs and reinforcements mid. */
    static double handValue(Board b, CardId id) {
        CardDef def = b.catalog().cards().get(id);
        return switch (def) {
            case CardDef.CombatCard.Standard st -> st.majorAttack() + st.majorHealth() + 0.5 * (st.minorAttack() + st.minorHealth());
            case CardDef.CombatCard.Reinforcement r -> 5 + r.abilities().size();
            case CardDef.TechnologyCard t -> 7;
            case null -> 0;
        };
    }

    /**
     * The Stage III Leadership cards' Regrouping decisions (BW11, {@code LEAD-BW-050}). None of them
     * can be declined, so every offered command is scored and the best one taken: Tactical Mastery's
     * token where we already stand, Scorched Earth Policy's unit into a safe area, Psi-Disruptor on the
     * planet holding most enemy strength and its retreat where fewest units are lost, Return To Aiur's
     * option that leaves the most transports, Ultimate Sacrifice where it kills the most for the least.
     */
    private Optional<Decision> leadershipEffect(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command c : s.input().legal()) {
            Double score = switch (c) {
                case Command.PlaceConquestPointToken t -> conquestTokenValue(b, t.planet(), t.areaIndex());
                case Command.PlaceFreeLeadershipUnit u -> b.strength(b.def(u.unit()))
                        + (b.baseIn(u.planet(), u.areaIndex()).filter(base -> base.id().owner().equals(b.me())).isPresent() ? 1 : 0)
                        - b.enemyUnitsIn(u.planet(), u.areaIndex()).size() * 2.0
                        + b.areaValue(u.planet(), u.areaIndex()) * 0.2;
                case Command.ChoosePsiDisruptorPlanet p -> b.enemyUnitsOn(p.planet()).stream()
                        .mapToDouble(unit -> b.strength(unit.id())).sum() + b.planetValue(p.planet()) * 0.1;
                case Command.RetreatFromPsiDisruptor r -> retreatValue(b, r);
                case Command.UseReturnToAiur a -> a.routes().size() - a.destroyedFirst().size() * 0.9;
                case Command.UseUltimateSacrifice u -> sacrificeValue(b, u);
                default -> null;
            };
            if (score != null) {
                candidates.add(new Candidate(c, score));
            }
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().tactical(), NAME));
    }

    /** A token pays whoever controls its area: ours now, then empty areas where we stand on the planet. */
    static double conquestTokenValue(Board b, PlanetId planet, int areaIndex) {
        if (b.controls(b.me(), planet, areaIndex)) {
            return 10 + (b.baseOf(b.me(), planet).isPresent() ? 2 : 0);
        }
        for (PlayerId other : b.opponents()) {
            if (b.controls(other, planet, areaIndex)) {
                return -5 - (b.hasEnemyBaseOn(planet) ? 2 : 0);
            }
        }
        double v = b.hasPresence(b.me(), planet) ? 4 : 0;
        v += b.baseOf(b.me(), planet).isPresent() ? 2 : 0;
        v -= b.enemyUnitsOn(planet).size() * 0.5;
        return v;
    }

    /** {@code BTL-BG-300}/{@code 310}: units past the destination's limit die; a friendly base there helps. */
    static double retreatValue(Board b, Command.RetreatFromPsiDisruptor r) {
        PlanetId far = b.routePlanets(r.route()).stream()
                .filter(p -> b.unitsOn(p).stream().noneMatch(u -> r.units().contains(u.id())))
                .findFirst().orElse(null);
        if (far == null) {
            return 0;
        }
        int room = b.area(far, r.destAreaIndex()).unitLimit() - b.unitsIn(far, r.destAreaIndex()).size();
        int lost = Math.max(0, r.units().size() - Math.max(0, room));
        return -lost * 3.0 + (b.baseOf(b.me(), far).isPresent() ? 2 : 0) + b.areaValue(far, r.destAreaIndex()) * 0.1;
    }

    /** Every non-hero unit in the area dies, the sacrificed one too: enemy strength killed minus our own lost. */
    static double sacrificeValue(Board b, Command.UseUltimateSacrifice u) {
        Unit sacrificed = b.state().units().get(u.sacrificed());
        if (sacrificed == null || sacrificed.inArea().isEmpty()) {
            return Double.NEGATIVE_INFINITY;
        }
        PlanetId planet = sacrificed.inArea().get().planet();
        double v = -b.strength(u.sacrificed());
        for (Unit unit : b.unitsIn(planet, u.areaIndex())) {
            if (unit.id().equals(u.sacrificed()) || UnitQuery.isHero(unit)) {
                continue;
            }
            double strength = b.strength(unit.id());
            v += UnitQuery.controllerOf(unit).equals(b.me()) ? -strength : strength;
        }
        return v;
    }
}
