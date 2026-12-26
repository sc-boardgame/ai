package ai.brain.reflex;

import ai.brain.board.Board;
import engine.catalog.ResourceType;
import engine.command.Command;
import engine.command.Payment;
import engine.query.RegroupingQuery;
import engine.query.ResourcePaymentQuery;
import engine.query.ResourcePaymentQuery.PaymentOutcome;
import engine.state.ResourceCard;
import engine.state.ResourceCardId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Composes the {@code Payment} of a construction command (docs/architecture.md §6.1): the price is
 * read off the engine's canonical payment, then paid from permanent resources first
 * ({@code RES-BG-060}, they can never be lost), then from Resource cards the seat is about to lose at
 * Regrouping — no base on the planet or an enemy unit in the area ({@code REGR-BG-040}/{@code 050}) —
 * force-mining those to deny them ({@code RES-BG-070}…{@code 090}, the rulebook's own tip), then
 * from the rest by lowest remaining capacity. The result is checked with the engine's own
 * {@code isLegalAssignment}; when it cannot cover the price the canonical payment stands.
 */
public final class PaymentPlanner {

    private PaymentPlanner() {
    }

    /** One card the seat may assign workers to, as the allocator sees it. */
    public record Source(ResourceCardId card, ResourceType type, int capacity, int existing, boolean permanent, boolean atRisk,
                         boolean forceMineOk) {
    }

    public static Payment compose(Board b, Payment canonical) {
        Map<ResourceType, Integer> price = priceOf(b, canonical);
        if (price.isEmpty()) {
            return canonical;
        }
        List<Source> sources = sources(b);
        Optional<Map<ResourceCardId, Integer>> workers = allocate(price, sources);
        if (workers.isEmpty()) {
            return canonical;
        }
        if (!ResourcePaymentQuery.isLegalAssignment(b.state(), b.catalog(), b.me(), workers.get())) {
            return canonical;
        }
        return new Payment(workers.get(), canonical.tokens());
    }

    /** The command with its payment replaced, for the construction kinds that carry one. */
    public static Command withPayment(Command c, Payment p) {
        return switch (c) {
            case Command.BuildWorkers x -> new Command.BuildWorkers(x.player(), x.order(), x.count(), p, x.useSpecialDiscount());
            case Command.BuildTransport x -> new Command.BuildTransport(x.player(), x.order(), x.route(), p, x.useSpecialDiscount());
            case Command.BuildUnit x -> new Command.BuildUnit(x.player(), x.order(), x.unit(), x.areaIndex(), p, x.destroys(), x.useSpecialDiscount());
            case Command.BuildUnitOntoLeadershipCard x ->
                    new Command.BuildUnitOntoLeadershipCard(x.player(), x.order(), x.unit(), x.card(), p, x.useSpecialDiscount());
            case Command.BuildBase x -> new Command.BuildBase(x.player(), x.order(), x.areaIndex(), p, x.useSpecialDiscount());
            case Command.PurchaseBuildingOrModule x ->
                    new Command.PurchaseBuildingOrModule(x.player(), x.order(), x.upgrade(), p, x.useSpecialDiscount());
            case Command.PurchaseTechnology x -> new Command.PurchaseTechnology(x.player(), x.order(), x.techName(), p);
            default -> c;
        };
    }

    public static Optional<Payment> paymentOf(Command c) {
        return switch (c) {
            case Command.BuildWorkers x -> Optional.of(x.payment());
            case Command.BuildTransport x -> Optional.of(x.payment());
            case Command.BuildUnit x -> Optional.of(x.payment());
            case Command.BuildUnitOntoLeadershipCard x -> Optional.of(x.payment());
            case Command.BuildBase x -> Optional.of(x.payment());
            case Command.PurchaseBuildingOrModule x -> Optional.of(x.payment());
            case Command.PurchaseTechnology x -> Optional.of(x.payment());
            default -> Optional.empty();
        };
    }

    /** Re-composes the payment of a construction command; other commands pass through. */
    public static Command recompose(Board b, Command c) {
        return paymentOf(c).map(p -> withPayment(c, compose(b, p))).orElse(c);
    }

    /** The price by resource type, read off the canonical payment's worker assignment. */
    public static Map<ResourceType, Integer> priceOf(Board b, Payment canonical) {
        Map<ResourceType, Integer> price = new EnumMap<>(ResourceType.class);
        for (Map.Entry<ResourceCardId, Integer> e : canonical.workers().entrySet()) {
            ResourcePaymentQuery.typeOf(b.state(), b.catalog(), e.getKey())
                    .ifPresent(t -> price.merge(t, e.getValue(), Integer::sum));
        }
        return price;
    }

    /** How many more workers our cards of each type take this round before force-mining. */
    public static Map<ResourceType, Integer> room(Board b) {
        Map<ResourceType, Integer> room = new EnumMap<>(ResourceType.class);
        sources(b).forEach(s -> room.merge(s.type(), s.capacity(), Integer::sum));
        return room;
    }

    static List<Source> sources(Board b) {
        List<Source> out = new ArrayList<>();
        for (ResourceCardId card : ResourcePaymentQuery.availableResourceCards(b.state(), b.catalog(), b.me())) {
            Optional<ResourceType> type = ResourcePaymentQuery.typeOf(b.state(), b.catalog(), card);
            Optional<Integer> capacity = ResourcePaymentQuery.capacityOf(b.state(), b.catalog(), card);
            if (type.isEmpty() || capacity.isEmpty()) {
                continue;
            }
            int existing = 0;
            // The engine's classification folds in workers parked earlier this round (RES-BG-040):
            // probe how many more still classify as NORMAL to learn the remaining normal room.
            int room = 0;
            while (room < capacity.get()
                    && ResourcePaymentQuery.classify(b.state(), b.catalog(), b.me(), card, room + 1) == PaymentOutcome.NORMAL) {
                room++;
            }
            boolean permanent = card instanceof ResourceCardId.PermanentResourceId;
            boolean atRisk = false;
            boolean forceMineOk = false;
            if (card instanceof ResourceCardId.AreaResourceCardId area) {
                ResourceCard rc = b.state().resourceCards().get(area);
                boolean ours = rc != null && rc.owner().filter(b.me()::equals).isPresent();
                boolean noBase = !RegroupingQuery.hasFriendlyBaseOnPlanet(b.state(), b.me(), area.planet());
                boolean enemyInArea = RegroupingQuery.hasEnemyUnitInArea(b.state(), b.me(), area.planet(), area.areaIndex());
                atRisk = ours && (noBase || enemyInArea);
                forceMineOk = ResourcePaymentQuery.classify(b.state(), b.catalog(), b.me(), card, room + 1)
                        == PaymentOutcome.SINGLE_FORCE_MINE;
            }
            out.add(new Source(card, type.get(), room, existing, permanent, atRisk, forceMineOk));
        }
        return out;
    }

    /**
     * Pure allocation over {@link Source}s (capacity = remaining normal room): permanent first, then
     * at-risk cards (force-mined by one when allowed), then the rest by smallest room.
     */
    static Optional<Map<ResourceCardId, Integer>> allocate(Map<ResourceType, Integer> price, List<Source> sources) {
        Map<ResourceCardId, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<ResourceType, Integer> need : price.entrySet()) {
            int remaining = need.getValue();
            List<Source> ofType = new ArrayList<>(sources.stream().filter(s -> s.type() == need.getKey()).toList());
            ofType.sort(Comparator
                    .comparingInt((Source s) -> s.permanent() ? 0 : s.atRisk() ? 1 : 2)
                    .thenComparingInt(Source::capacity)
                    .thenComparing(s -> s.card().toString()));
            for (Source s : ofType) {
                if (remaining == 0) {
                    break;
                }
                int take = Math.min(remaining, s.capacity());
                if (s.atRisk() && s.forceMineOk() && take == s.capacity() && remaining > take) {
                    take++; // RES-BG-070: one extra worker depletes what we are losing anyway
                }
                if (take > 0) {
                    out.merge(s.card(), take, Integer::sum);
                    remaining -= take;
                }
            }
            if (remaining > 0) {
                return Optional.empty();
            }
        }
        return Optional.of(out);
    }
}
