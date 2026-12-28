package ai.app;

import ai.brain.seat.BattleLog;
import ai.strategist.context.CardsInPlay;
import engine.catalog.Catalog;
import engine.state.EventCardId;
import engine.state.LeadershipCardId;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.UnitId;
import engine.view.RedactedEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The course of the game in a few lines, for the in-game chat: what every order did, the battles,
 * the points. Made only of what all players saw. The orders of this and the last round are told one by one, of
 * earlier rounds only what people still talk about.
 */
final class TableStory {

    private static final int LONGEST = 6_000;

    private record Entry(int round, boolean lasting, String text) {
    }

    private final PlayerId seat;
    private final Catalog catalog;
    private final TableChat.Planner planner;
    private final Deque<Entry> entries = new ArrayDeque<>();
    private int round;
    private String order = "";
    private String reason = "";
    private final List<String> did = new ArrayList<>();
    private Optional<RedactedEvent.OrderTokenPlacedInBattle> battle = Optional.empty();
    private final List<String> shown = new ArrayList<>();

    TableStory(PlayerId seat, Catalog catalog, TableChat.Planner planner) {
        this.seat = seat;
        this.catalog = catalog;
        this.planner = planner;
    }

    /** @param battles the log with this event already in it */
    void onEvent(RedactedEvent event, BattleLog battles) {
        switch (event) {
            case RedactedEvent.PlanningPhaseBegan e -> {
                endOrder();
                round = e.round();
                entries.removeIf(old -> !old.lasting() && old.round() < round - 1);
            }
            case RedactedEvent.OrderRevealed e -> {
                endOrder();
                order = e.owner().leader() + ": " + (e.special() ? "special " : "") + e.type().name().toLowerCase() + " order on " + e.planet().name();
                reason = e.owner().equals(seat) ? because(planner.reason(e.type(), e.planet())) : "";
            }
            case RedactedEvent.OrderReturned _ -> endOrder();
            case RedactedEvent.EventCardDrawn e -> did(e.player().leader() + " draws an Event card");
            case RedactedEvent.WorkersBuilt e -> did(e.count() + " workers");
            case RedactedEvent.TransportBuilt _ -> did("a transport");
            case RedactedEvent.UnitBuilt e -> did("builds " + e.unit().type().key());
            case RedactedEvent.BaseBuilt e -> did("a new base on " + e.planet().name());
            case RedactedEvent.BuildingPurchased e -> did("building " + catalog.buildings().get(e.building()).printedName());
            case RedactedEvent.ModulePurchased e -> did("module " + e.module().type().name().replace('_', ' ').toLowerCase());
            case RedactedEvent.TechnologyPurchased e -> did("technology " + e.techName());
            case RedactedEvent.UnitMoved e -> did(e.unit().type().key() + " to " + area(e.planet(), e.areaIndex()));
            case RedactedEvent.DefendOrderBegan e -> tell(false, e.player().leader() + " puts a guard token on " + area(e.planet(), e.areaIndex()) + " with a Defend order"
                    + (e.player().equals(seat) ? because(planner.reasonToDefend(e.planet())) : ""));
            case RedactedEvent.OrderTokenPlacedInBattle e -> {
                battle = Optional.of(e);
                shown.clear();
            }
            case RedactedEvent.SkirmishCardsRevealed e -> battle.ifPresent(b ->
                    shown.add(b.attacker().leader() + " " + cards(e.attacker()) + " against " + b.defender().leader() + " " + cards(e.defender())));
            case RedactedEvent.BattleConcluded _ -> {
                battle = Optional.empty();
                battles.thisRound().stream().reduce((a, b) -> b).ifPresent(b -> tell(true, "battle at " + area(b.planet(), b.area()) + ": " + b.attacker().leader()
                        + " attacked " + b.defender().leader() + (b.taken() ? " and took the area" : " and was beaten back") + "; " + b.attacker().leader() + " lost "
                        + counted(b.lostBy(b.attacker())) + ", " + b.defender().leader() + " lost " + counted(b.lostBy(b.defender()))
                        + (shown.isEmpty() ? "" : "; cards " + String.join("; ", shown))));
            }
            case RedactedEvent.UnitDestroyed e when battle.isEmpty() -> tell(false, e.player().leader() + " loses " + e.unit().type().key());
            case RedactedEvent.BaseDestroyed e -> tell(true, "a base of " + e.player().leader() + " is destroyed");
            case RedactedEvent.ConquestPointsGained e -> tell(true, e.player().leader() + " gains " + e.amount() + " conquest points");
            case RedactedEvent.ConquestPointsLost e -> tell(true, e.player().leader() + " loses " + e.amount() + " conquest points");
            case RedactedEvent.EventCardExecuted e -> tell(false, e.player().leader() + " plays the Event card " + name(e.card()));
            case RedactedEvent.LeadershipCardsRevealed e -> e.chosen().entrySet().stream().sorted(Comparator.comparing(c -> c.getKey().leader()))
                    .forEach(c -> tell(true, c.getKey().leader() + " chose the Leadership card " + name(c.getValue())));
            case RedactedEvent.StartingForcesPlaced e -> tell(true, e.player().leader() + " starts on " + e.planet().name() + " with "
                    + counted(units(e.unitAreas().keySet())) + ", " + e.workersGranted() + " workers, " + e.transports().size() + " transports");
            case RedactedEvent.UnitsGrantedByEventCard e -> tell(false, e.player().leader() + " gets " + counted(units(e.units())) + " on "
                    + area(e.planet(), e.areaIndex()) + " from the Event card " + name(e.card()));
            case RedactedEvent.FreeLeadershipUnitPlaced e -> tell(false, e.player().leader() + " gets " + e.unit().type().key() + " on "
                    + area(e.planet(), e.areaIndex()) + " from the Leadership card " + name(e.card()));
            case RedactedEvent.UnitsMovedFromLeadershipCard e -> tell(false, e.player().leader() + " moves " + counted(units(e.units())) + " to "
                    + area(e.planet(), e.areaIndex()) + " from the Leadership card " + name(e.card()));
            case RedactedEvent.HeroPlaced e -> tell(true, e.player().leader() + " places the hero of " + name(e.card()) + " on " + area(e.planet(), e.areaIndex()));
            case RedactedEvent.HeroRespawned e -> tell(true, e.player().leader() + "'s hero of " + name(e.card()) + " is back on " + area(e.planet(), e.areaIndex()));
            case RedactedEvent.BuildingGrantedByEventCard e -> tell(false, e.player().leader() + " gets the building "
                    + catalog.buildings().get(e.building()).printedName() + " from the Event card " + name(e.card()));
            case RedactedEvent.TechnologyGrantedByEventCard e -> tell(false, e.player().leader() + " gets the technology " + e.techName() + " from the Event card " + name(e.card()));
            case RedactedEvent.PlayerEliminated e -> tell(true, e.player().leader() + " is out of the game");
            case RedactedEvent.GameEnded e -> tell(true, "the game ends, won by " + e.winners().stream().map(PlayerId::leader).sorted().collect(Collectors.joining(", ")));
            case RedactedEvent.MoveUndone e -> did(e.player().leader() + " takes the last move back");
            default -> { }
        }
    }

    private static String because(String reason) {
        return reason.isEmpty() ? "" : " (your reason: " + reason.replaceAll("\\s+", " ").trim() + ")";
    }

    private void did(String what) {
        if (order.isEmpty()) {
            tell(false, what);
        } else {
            did.add(what);
        }
    }

    private void tell(boolean lasting, String text) {
        endOrder();
        entries.add(new Entry(round, lasting, text));
    }

    private void endOrder() {
        if (!order.isEmpty()) {
            entries.add(new Entry(round, false, order + (did.isEmpty() ? "" : ": " + counted(did)) + reason));
        }
        order = "";
        reason = "";
        did.clear();
    }

    /** What happened, by round; the oldest is left out if it gets too long. */
    String text() {
        List<String> lines = new ArrayList<>();
        int shown = -1;
        for (Entry e : entries) {
            if (e.round() != shown) {
                shown = e.round();
                lines.add(shown == 0 ? "Setup:" : "Round " + shown + ":");
            }
            lines.add("- " + e.text());
        }
        if (!order.isEmpty()) {
            lines.add("- " + order + ", going on now" + (did.isEmpty() ? "" : ": " + counted(did)) + reason);
        }
        int length = lines.stream().mapToInt(l -> l.length() + 1).sum();
        int from = 0;
        while (length > LONGEST) {
            length -= lines.get(from++).length() + 1;
        }
        return lines.subList(from, lines.size()).stream().map(l -> l + "\n").collect(Collectors.joining());
    }

    static String counted(Collection<String> things) {
        return things.isEmpty() ? "nothing" : things.stream().distinct().map(t -> {
            long n = things.stream().filter(t::equals).count();
            return n == 1 ? t : n + "x " + t;
        }).collect(Collectors.joining(", "));
    }

    private static String area(PlanetId planet, int area) {
        return planet.name() + " area " + area;
    }

    private static List<String> units(Collection<UnitId> units) {
        return units.stream().map(u -> u.type().key()).sorted().toList();
    }

    private String name(EventCardId card) {
        return catalog.eventCards().get(card).printedName();
    }

    private String name(LeadershipCardId card) {
        return catalog.leadershipCards().get(card).printedName();
    }

    private String cards(RedactedEvent.SkirmishCardsRevealed.SideResult side) {
        return Stream.concat(Stream.of(side.standard()), side.reinforcement().stream()).map(id -> CardsInPlay.played(catalog, id)).collect(Collectors.joining(" with "))
                + ", in the end " + side.finalAttack() + "/" + side.finalHealth();
    }
}
