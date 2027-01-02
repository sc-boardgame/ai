package ai.tactician;

import ai.brain.belief.OrderPriors;
import ai.brain.seat.SeatMemory;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.EventCardDef;
import engine.catalog.FactionSheetDef;
import engine.catalog.LeadershipCardDef;
import engine.catalog.Stage;
import engine.query.CatalogAvailabilityQuery;
import engine.query.FactionSheetQuery;
import engine.query.LeadershipCardOfferingQuery;
import engine.query.OrderPlacementQuery;
import engine.query.ScenarioQuery;
import engine.query.SetupQuery;
import engine.state.BattleSide;
import engine.state.BattleStep;
import engine.state.CardId;
import engine.state.CombatCardSlot;
import engine.state.EventCard;
import engine.state.EventCardId;
import engine.state.EventCardLocation;
import engine.state.Flow;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.LeadershipCardId;
import engine.state.Order;
import engine.state.OrderId;
import engine.state.OrderType;
import engine.state.PendingLeadershipChoice;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.Rng;
import engine.state.Ruleset;
import engine.state.Skirmish;
import engine.state.Variant;
import engine.view.PlayerView;
import engine.view.RedactedOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import org.pcollections.HashTreePMap;
import org.pcollections.HashTreePSet;
import org.pcollections.PMap;
import org.pcollections.PSet;
import org.pcollections.PVector;
import org.pcollections.TreePVector;

/**
 * Turns a redacted {@link PlayerView} into one full {@link GameState} the engine can run
 * (docs/architecture.md §5.4, "Determinizer"): every hidden field is filled in consistently with
 * what the view shows — opponents' hands and every draw pile from each faction's card pool minus
 * the cards visible elsewhere, face-down orders from each owner's remaining token supply (our own
 * from memory), the Event deck from the unseen cards stacked by stage, opponents' face-down battle
 * cards from their sampled hands, pending Leadership commitments from the cards still offered, and
 * a fresh seeded RNG. Redacting the sample for the viewer gives back the view.
 */
public final class Determinizer {

    private Determinizer() {
    }

    public static GameState sample(PlayerView view, Catalog catalog, SeatMemory memory, long seed) {
        SplittableRandom rnd = new SplittableRandom(seed);
        GameState state = view.state();
        PlayerId me = view.player();

        // --- cards: hands, draw piles, opponents' face-down battle cards -----------------------
        Set<CardId> visibleInBattle = new HashSet<>();
        Optional<Frame.BattleFrame> battle = topBattle(state);
        battle.ifPresent(f -> {
            for (Skirmish sk : f.skirmishes()) {
                for (BattleSide side : BattleSide.values()) {
                    sk.cardsOf(side).standard().ifPresent(visibleInBattle::add);
                    sk.cardsOf(side).reinforcement().ifPresent(visibleInBattle::add);
                }
            }
        });
        PMap<PlayerId, Player> players = HashTreePMap.empty();
        Map<PlayerId, List<CardId>> sampledHands = new HashMap<>();
        Map<PlayerId, List<CardId>> spare = new HashMap<>();
        for (Player p : state.players().values()) {
            boolean isMe = p.id().equals(me);
            List<CardId> unseen = new ArrayList<>();
            for (CardId id : catalog.factionCardPool().getOrDefault(p.faction(), TreePVector.empty())) {
                CardDef def = catalog.cards().get(id);
                if (def == null || !CatalogAvailabilityQuery.isReachable(state, def)) {
                    continue;
                }
                if (p.technologyDeck().contains(id) || p.discardPile().contains(id) || p.playAreaTechnologies().contains(id)
                        || p.hand().contains(id) || visibleInBattle.contains(id)) {
                    continue;
                }
                unseen.add(id);
            }
            Collections.shuffle(unseen, new java.util.Random(rnd.nextLong()));
            // Cards the belief model knows to be in this opponent's hand go there first.
            List<CardId> known = new ArrayList<>();
            for (CardId id : memory.cards().knownInHandOf(p.id())) {
                if (unseen.remove(id)) {
                    known.add(id);
                }
            }
            int blanks = blankStandards(battle, p.id(), me);
            List<CardId> forBattle = take(unseen, blanks);
            int handSize = view.handSizes().getOrDefault(p.id(), 0);
            List<CardId> hand = isMe ? new ArrayList<>(p.hand()) : new ArrayList<>(known.subList(0, Math.min(known.size(), handSize)));
            if (!isMe) {
                hand.addAll(take(unseen, handSize - hand.size()));
            }
            List<CardId> pile = take(unseen, view.combatCardDrawPileSizes().getOrDefault(p.id(), 0));
            sampledHands.put(p.id(), forBattle);
            spare.put(p.id(), unseen);
            players = players.plus(p.id(), new Player(p.id(), p.faction(), p.conquestPoints(), p.workerPool(),
                    p.buildingLevels(), p.moduleCounts(), TreePVector.from(pile),
                    isMe ? p.hand() : HashTreePSet.from(hand), p.discardPile(), p.technologyDeck(),
                    p.playAreaTechnologies(), p.eliminated(), p.resourceTokens(), p.chosenLeadershipCards(),
                    p.leadershipCardsInPlayArea(), p.specialOrderPool(), p.armedLeadershipCards(),
                    p.lostComponents()));
        }

        // --- the flow stack: battle placeholders and leadership commitments -----------------------
        PVector<Frame> stack = state.flow().stack();
        if (battle.isPresent()) {
            stack = stack.with(0, fillBattle(battle.get(), me, sampledHands));
        }
        if (!stack.isEmpty()) {
            stack = stack.with(0, fillLeadership(stack.get(0), state, catalog, rnd));
        }

        // --- orders -----------------------------------------------------------------------------
        Orders orders = sampleOrders(view, catalog, memory, stack, rnd);

        // --- the Event deck ---------------------------------------------------------------------
        List<EventCardId> unseenEvents = new ArrayList<>();
        for (EventCardId id : SetupQuery.eventCardsInGame(state, catalog).keySet()) {
            if (!state.eventCards().containsKey(id)) {
                unseenEvents.add(id);
            }
        }
        unseenEvents.sort(java.util.Comparator.comparingInt(EventCardId::index));
        Collections.shuffle(unseenEvents, new java.util.Random(rnd.nextLong()));
        unseenEvents.sort((a, b) -> stageOf(catalog, a).compareTo(stageOf(catalog, b)));
        PMap<EventCardId, EventCard> eventCards = state.eventCards();
        // REGR-BG-140: once Step 8 has begun every drawn card has been revealed to its owner, so an
        // opponent's hidden cards are Revealed(owner) rather than DrawnUnread — which is what makes
        // him, not us, the current player of the step.
        boolean playStep = !stack.isEmpty() && stack.get(0) instanceof Frame.RegroupingFrame rf
                && rf.step().compareTo(engine.state.RegroupingStep.PLAY_EVENT_CARDS) >= 0;
        for (Map.Entry<PlayerId, Integer> held : view.drawnEventCardCounts().entrySet()) {
            if (ScenarioQuery.isDesperateAlliance(state)) {
                // SCEN-BW-410: nobody draws; what he holds is some of the cards he could choose and has not played.
                List<EventCardId> choices = new ArrayList<>(ScenarioQuery.eventCardChoices(state, catalog, held.getKey()));
                choices.removeAll(state.eventCards().keySet());
                Collections.shuffle(choices, new java.util.Random(rnd.nextLong()));
                for (EventCardId id : take(choices, held.getValue())) {
                    eventCards = eventCards.plus(id, new EventCard(id, new EventCardLocation.SetAside(held.getKey())));
                }
                continue;
            }
            boolean revealedToOwner = playStep && !held.getKey().equals(me);
            for (EventCardId id : take(unseenEvents, held.getValue())) {
                EventCardLocation location = revealedToOwner
                        ? new EventCardLocation.Revealed(held.getKey()) : new EventCardLocation.DrawnUnread(held.getKey());
                eventCards = eventCards.plus(id, new EventCard(id, location));
            }
        }
        // The top card's stage is printed on its back: nothing of an earlier stage is left in the deck,
        // least of all in one rebuilt from the discarded Stage III cards (VAR-BG-030).
        Stage top = view.eventDeckTopStage();
        if (top != null) {
            unseenEvents.removeIf(id -> stageOf(catalog, id).compareTo(top) < 0);
        }
        PVector<EventCardId> deck = TreePVector.from(take(unseenEvents, view.eventDeckSize()));

        Flow flow = state.flow();
        return new GameState(
                new Flow(flow.round(), flow.firstPlayer(), flow.turnOrder(), stack),
                Rng.seeded(rnd.nextLong()),
                withoutUndo(state.ruleset()),
                players,
                state.planets(),
                state.routes(),
                state.units(),
                orders.orders(),
                orders.stacks(),
                state.bases(),
                state.installations(),
                state.transports(),
                state.resourceCards(),
                eventCards,
                deck,
                state.guardTokens(), state.conquestPointTokens(), state.transportImmunity(), state.scenarioItems(),
                state.forfeited(), TreePVector.empty());
    }

    /** Nobody undoes a move in a sample, and keeping the state before every move takes time. */
    private static Ruleset withoutUndo(Ruleset ruleset) {
        return new Ruleset(ruleset.broodWar(), ruleset.variants().minus(Variant.UNDO));
    }

    // --- orders ---------------------------------------------------------------------------------------

    private record Orders(PMap<OrderId, Order> orders, PMap<PlanetId, PVector<OrderId>> stacks) {
    }

    /**
     * {@code PLAN-BG-015}/{@code PLAN-BG-060}: backs are public, faces are not. Our own tokens come
     * from memory; each opponent's are drawn from his remaining supply (printed token counts minus
     * what he has revealed this round) with a prior from the planet's context.
     */
    private static Orders sampleOrders(PlayerView view, Catalog catalog, SeatMemory memory, PVector<Frame> stack,
                                       SplittableRandom rnd) {
        GameState state = view.state();
        PlayerId me = view.player();
        Map<PlayerId, Map<OrderType, Integer>> normalLeft = new HashMap<>();
        Map<PlayerId, Map<OrderType, Integer>> specialLeft = new HashMap<>();
        for (Player p : state.players().values()) {
            FactionSheetDef sheet = FactionSheetQuery.forPlayer(state, catalog, p.id());
            Map<OrderType, Integer> normal = new EnumMap<>(OrderType.class);
            Map<OrderType, Integer> special = new EnumMap<>(OrderType.class);
            int sets = ScenarioQuery.pieceSets(state, p.id());
            for (OrderType t : OrderType.values()) {
                normal.put(t, sets * sheet.normalOrderTokenCounts().getOrDefault(t, 0));
                special.put(t, sets * sheet.specialOrderTokenCounts().getOrDefault(t, 0) - p.specialOrderPool().getOrDefault(t, 0)
                        - p.lostComponents().specialOrders().getOrDefault(t, 0));
            }
            for (SeatMemory.RevealedOrder r : memory.revealedBy(p.id())) {
                Map<OrderType, Integer> m = r.special() ? special : normal;
                m.merge(r.type(), -1, Integer::sum);
            }
            normalLeft.put(p.id(), normal);
            specialLeft.put(p.id(), special);
        }

        // EXEC-BG-030: the revealed order is public — its id on the Execution frame and, once its
        // resolution frame is open, that frame's planet; otherwise memory's last public reveal.
        Optional<OrderId> revealed = Optional.empty();
        Optional<PlanetId> revealedPlanet = Optional.empty();
        for (Frame f : stack) {
            switch (f) {
                case Frame.ExecutionFrame ex -> {
                    if (revealed.isEmpty()) {
                        revealed = ex.revealed();
                    }
                }
                case Frame.BuildFrame bf -> {
                    revealed = Optional.of(bf.order());
                    revealedPlanet = Optional.of(bf.planet());
                }
                case Frame.MobilizeFrame mf -> {
                    revealed = Optional.of(mf.order());
                    revealedPlanet = Optional.of(mf.planet());
                }
                case Frame.ResearchFrame rf -> {
                    revealed = Optional.of(rf.order());
                    revealedPlanet = Optional.of(rf.planet());
                }
                case Frame.BattleFrame bt -> {
                    revealed = Optional.of(bt.order());
                    revealedPlanet = Optional.of(bt.planet());
                }
                default -> {
                }
            }
            if (revealedPlanet.isPresent()) {
                break;
            }
        }
        if (revealed.isPresent() && revealedPlanet.isEmpty()) {
            OrderId id = revealed.get();
            revealedPlanet = memory.lastRevealed()
                    .filter(r -> r.owner().equals(id.owner()) && r.type() == id.type())
                    .map(SeatMemory.RevealedOrder::planet);
        }

        // Pass 1: a type for every slot, bottom to top per planet.
        record Slot(PlanetId planet, PlayerId owner, OrderType type, boolean special, boolean revealed) {
        }
        List<PlanetId> planets = new ArrayList<>(view.orderStacks().keySet());
        planets.sort(java.util.Comparator.comparing(PlanetId::name));
        Map<PlanetId, List<Slot>> slots = new HashMap<>();
        boolean revealedPlaced = false;
        for (PlanetId planet : planets) {
            PVector<RedactedOrder> redacted = view.orderStacks().get(planet);
            List<ai.brain.seat.PlacedOrder> mine = memory.ownOrdersOn(planet);
            long myTokens = redacted.stream().filter(o -> o.owner().equals(me)).count();
            int mineUsed = 0;
            List<Slot> out = new ArrayList<>();
            for (int i = 0; i < redacted.size(); i++) {
                PlayerId owner = redacted.get(i).owner();
                boolean top = i == redacted.size() - 1;
                boolean isRevealed = revealed.isPresent() && top && owner.equals(revealed.get().owner())
                        && revealedPlanet.map(planet::equals).orElse(false);
                OrderType type;
                boolean special;
                if (isRevealed) {
                    type = revealed.get().type();
                    special = revealed.get().special();
                    revealedPlaced = true;
                } else if (owner.equals(me) && myTokens == mine.size() && mineUsed < mine.size()) {
                    type = mine.get(mineUsed).type();
                    special = mine.get(mineUsed).special();
                    mineUsed++;
                } else {
                    OrderType[] chosen = new OrderType[1];
                    boolean[] sp = new boolean[1];
                    pick(state, owner, planet, normalLeft.get(owner), specialLeft.get(owner), memory.habits().of(owner), rnd,
                            chosen, sp);
                    type = chosen[0];
                    special = sp[0];
                }
                if (special) {
                    specialLeft.get(owner).merge(type, -1, Integer::sum);
                } else {
                    normalLeft.get(owner).merge(type, -1, Integer::sum);
                }
                out.add(new Slot(planet, owner, type, special, isRevealed));
            }
            slots.put(planet, out);
        }
        // A revealed order whose planet is unknown: its owner's top-most token somewhere.
        if (revealed.isPresent() && !revealedPlaced) {
            for (PlanetId planet : planets) {
                List<Slot> list = slots.get(planet);
                if (!list.isEmpty() && list.get(list.size() - 1).owner().equals(revealed.get().owner())) {
                    Slot old = list.get(list.size() - 1);
                    list.set(list.size() - 1, new Slot(planet, old.owner(), revealed.get().type(), revealed.get().special(), true));
                    revealedPlaced = true;
                    break;
                }
            }
        }

        // Pass 2: indices per (owner, type, special) — the revealed order keeps its own index, the
        // rest fill the remaining indices from zero (PlanningDecider.placedCount semantics).
        Map<OrderId, Integer> next = new HashMap<>();
        Set<OrderId> used = new HashSet<>();
        if (revealed.isPresent() && revealedPlaced) {
            used.add(revealed.get());
        }
        PMap<OrderId, Order> orders = HashTreePMap.empty();
        PMap<PlanetId, PVector<OrderId>> stacks = HashTreePMap.empty();
        for (PlanetId planet : planets) {
            PVector<OrderId> ids = TreePVector.empty();
            for (Slot slot : slots.get(planet)) {
                OrderId id;
                if (slot.revealed() && revealed.isPresent()) {
                    id = revealed.get();
                } else {
                    OrderId key = new OrderId(slot.owner(), slot.type(), slot.special(), 0);
                    int index = next.getOrDefault(key, 0);
                    while (used.contains(new OrderId(slot.owner(), slot.type(), slot.special(), index))) {
                        index++;
                    }
                    next.put(key, index + 1);
                    id = new OrderId(slot.owner(), slot.type(), slot.special(), index);
                    used.add(id);
                }
                orders = orders.plus(id, new Order(id, planet));
                ids = ids.plus(id);
            }
            stacks = stacks.plus(planet, ids);
        }
        return new Orders(orders, stacks);
    }

    private static final OrderPriors PRIORS = OrderPriors.bundled();

    /**
     * The placement prior {@code P(type | owner, planet context)} of docs/architecture.md §5.5: the
     * learned table of {@link OrderPriors} for the planet's context, pulled toward what this owner
     * has actually revealed so far this game ({@code habits}, from
     * {@link ai.brain.belief.OpponentOrderHabits}).
     */
    private static void pick(GameState state, PlayerId owner, PlanetId planet, Map<OrderType, Integer> normal,
                             Map<OrderType, Integer> special, Map<OrderType, Integer> habits, SplittableRandom rnd,
                             OrderType[] type, boolean[] sp) {
        boolean base = OrderPlacementQuery.hasFriendlyBase(state, owner, planet);
        boolean units = OrderPlacementQuery.hasFriendlyUnit(state, owner, planet);
        OrderPriors.Context context = OrderPriors.contextOf(base, units);
        OrderType[] types = {OrderType.BUILD, OrderType.MOBILIZE, OrderType.RESEARCH};
        double[] prior = new double[3];
        for (int i = 0; i < 3; i++) {
            prior[i] = PRIORS.weight(context, types[i], habits, OrderPriors.DEFAULT_PSEUDO_COUNT);
        }
        double total = 0;
        double[] w = new double[3];
        for (int i = 0; i < 3; i++) {
            boolean normalLeft = normal.getOrDefault(types[i], 0) > 0;
            boolean specialLeft = special.getOrDefault(types[i], 0) > 0;
            w[i] = (normalLeft || specialLeft) ? prior[i] : 0;
            total += w[i];
        }
        if (total == 0) {
            type[0] = OrderType.BUILD;
            sp[0] = false;
            return;
        }
        double r = rnd.nextDouble() * total;
        int chosen = 2;
        for (int i = 0; i < 3; i++) {
            r -= w[i];
            if (r <= 0) {
                chosen = i;
                break;
            }
        }
        type[0] = types[chosen];
        sp[0] = normal.getOrDefault(types[chosen], 0) <= 0;
    }

    // --- battle ---------------------------------------------------------------------------------------

    private static Optional<Frame.BattleFrame> topBattle(GameState state) {
        PVector<Frame> stack = state.flow().stack();
        return !stack.isEmpty() && stack.get(0) instanceof Frame.BattleFrame f ? Optional.of(f) : Optional.empty();
    }

    /**
     * How many face-down standards of {@code player}'s cards the view blanked in the open battle: an
     * opponent's every placed standard, and the viewer's own deck-drawn standards, which the view
     * hides from him too ({@code BTL-BG-080} is a blind draw). A mind-controlled unit's card is its
     * original owner's ({@code KEY-BW-260}).
     */
    private static int blankStandards(Optional<Frame.BattleFrame> battle, PlayerId player, PlayerId me) {
        if (battle.isEmpty()) {
            return 0;
        }
        Frame.BattleFrame f = battle.get();
        int n = 0;
        for (Skirmish sk : f.skirmishes()) {
            for (BattleSide side : BattleSide.values()) {
                PlayerId controller = side == BattleSide.ATTACKER ? f.attacker() : f.defender();
                if (sk.cardOwner(side, CombatCardSlot.STANDARD, controller).equals(player) && isBlank(f, sk, side, controller.equals(me))) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Whether the view blanked this side's standard card in this skirmish. */
    private static boolean isBlank(Frame.BattleFrame f, Skirmish sk, BattleSide side, boolean isViewer) {
        Skirmish.CardPlacement p = sk.cardsOf(side);
        if (sk.cardsRevealed() || p.standard().isPresent() || p.faceUp()) {
            return false;
        }
        return isViewer ? p.standardFromDeck() : hasPlaced(f, side);
    }

    /** {@code BTL-BG-070}: the attacker places first; a side has placed once the step moved past it. */
    private static boolean hasPlaced(Frame.BattleFrame f, BattleSide side) {
        if (f.step().compareTo(BattleStep.PLACE_COMBAT_CARDS) > 0) {
            return true;
        }
        if (f.step() != BattleStep.PLACE_COMBAT_CARDS) {
            return false;
        }
        return side == BattleSide.ATTACKER && f.awaiting().map(a -> a == BattleSide.DEFENDER).orElse(false);
    }

    private static Frame fillBattle(Frame.BattleFrame f, PlayerId me, Map<PlayerId, List<CardId>> sampled) {
        PVector<Skirmish> out = TreePVector.empty();
        for (Skirmish sk : f.skirmishes()) {
            Skirmish.CardPlacement attacker = sk.attackerCards();
            Skirmish.CardPlacement defender = sk.defenderCards();
            if (isBlank(f, sk, BattleSide.ATTACKER, f.attacker().equals(me))) {
                attacker = fill(attacker, sampled.get(sk.cardOwner(BattleSide.ATTACKER, CombatCardSlot.STANDARD, f.attacker())));
            }
            if (isBlank(f, sk, BattleSide.DEFENDER, f.defender().equals(me))) {
                defender = fill(defender, sampled.get(sk.cardOwner(BattleSide.DEFENDER, CombatCardSlot.STANDARD, f.defender())));
            }
            out = out.plus(new Skirmish(sk.attackerUnit(), sk.defenderUnit(), sk.supportingUnits(), attacker, defender,
                    sk.splashTriggeredBy(), sk.cardsRevealed(), sk.revealedFinalHealth(), sk.revealedFinalAttack(),
                    sk.eligibleReinforcements()));
        }
        return f.withSkirmishes(out);
    }

    private static Skirmish.CardPlacement fill(Skirmish.CardPlacement placement, List<CardId> from) {
        if (placement.standard().isPresent() || placement.faceUp() || from == null || from.isEmpty()) {
            return placement;
        }
        return new Skirmish.CardPlacement(Optional.of(from.remove(0)), placement.reinforcement(),
                placement.standardFromDeck(), placement.faceUp());
    }

    // --- leadership -------------------------------------------------------------------------------

    /** {@code LEAD-BW-020}: opponents who have committed but not revealed get a card they could still choose. */
    private static Frame fillLeadership(Frame top, GameState state, Catalog catalog, SplittableRandom rnd) {
        Optional<PendingLeadershipChoice> pending = switch (top) {
            case Frame.SetupFrame f -> f.pendingLeadershipChoice();
            case Frame.RegroupingFrame f -> f.pendingLeadershipChoice();
            default -> Optional.empty();
        };
        if (pending.isEmpty()) {
            return top;
        }
        PendingLeadershipChoice choice = pending.get();
        PMap<PlayerId, LeadershipCardId> committed = choice.committed();
        for (Player p : state.players().values()) {
            if (committed.containsKey(p.id()) || choice.awaiting().contains(p.id()) || choice.deferred().contains(p.id())
                    || p.eliminated()) {
                continue;
            }
            List<LeadershipCardId> options = new ArrayList<>();
            for (Map.Entry<LeadershipCardId, LeadershipCardDef> e : catalog.leadershipCards().entrySet()) {
                if (e.getValue().faction() == p.faction() && e.getValue().stage() == choice.stage()
                        && !p.chosenLeadershipCards().contains(e.getKey()) && LeadershipCardOfferingQuery.isOffered(state, e.getValue())) {
                    options.add(e.getKey());
                }
            }
            if (!options.isEmpty()) {
                options.sort(java.util.Comparator.comparingInt(LeadershipCardId::index));
                committed = committed.plus(p.id(), options.get(rnd.nextInt(options.size())));
            }
        }
        PendingLeadershipChoice filled = new PendingLeadershipChoice(choice.stage(), committed, choice.awaiting(),
                choice.deferred(), choice.resolutions());
        return switch (top) {
            case Frame.SetupFrame f -> f.withPendingLeadershipChoice(Optional.of(filled));
            case Frame.RegroupingFrame f -> f.withPendingLeadershipChoice(Optional.of(filled));
            default -> top;
        };
    }

    // --- helpers ----------------------------------------------------------------------------------

    private static Stage stageOf(Catalog catalog, EventCardId id) {
        EventCardDef def = catalog.eventCards().get(id);
        return def == null ? Stage.III : def.stage();
    }

    private static <T> List<T> take(List<T> from, int n) {
        List<T> out = new ArrayList<>();
        for (int i = 0; i < n && !from.isEmpty(); i++) {
            out.add(from.remove(0));
        }
        return out;
    }

    static PSet<CardId> setOf(List<CardId> cards) {
        return HashTreePSet.from(cards);
    }
}
