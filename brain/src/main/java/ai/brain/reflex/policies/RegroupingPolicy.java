package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.CardDef;
import engine.catalog.EventCardDef;
import engine.catalog.EventCardEffect;
import engine.command.Command;
import engine.command.EventCardResolution;
import engine.query.EventCardTurnQuery;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.ResourceCard;
import engine.state.ResourceCardId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Regrouping's decisions ({@code REGR-BG-140}…{@code 180}): play the Event card whose printed
 * effect is worth most for us, resolved toward our own base planets and opponents' resources;
 * discard the weakest Combat cards down to the hand limit (a composed command — the engine offers
 * one canonical subset, {@code docs/architecture.md §6.2}); take the rest by their defaults.
 */
public final class RegroupingPolicy implements Policy {

    public static final String NAME = "reflex.regrouping";

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case REGROUPING_PLAY_EVENT_CARD -> eventCards(s);
            case DISCARD_TO_HAND_LIMIT -> discard(s);
            default -> Optional.empty();
        };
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
            };
        }
        return value;
    }

    /** How well a concrete resolution serves us: units onto our base planets, depletion onto opponents. */
    static double resolutionValue(Board b, Map<EventCardId, EventCardResolution> resolutions) {
        double value = 0;
        for (EventCardResolution r : resolutions.values()) {
            value += switch (r) {
                case EventCardResolution.GainUnitsChoice g ->
                        b.areaValue(g.planet(), g.areaIndex()) * 0.3
                                + (b.baseOf(b.me(), g.planet()).isPresent() ? 2 : 0)
                                - b.enemyUnitsIn(g.planet(), g.areaIndex()).size() * 3;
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
                default -> 0;
            };
        }
        return value;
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
}
