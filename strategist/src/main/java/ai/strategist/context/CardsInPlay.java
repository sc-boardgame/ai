package ai.strategist.context;

import ai.brain.board.Board;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.EventCardKind;
import engine.catalog.LeadershipCardDef;
import engine.state.CardId;
import engine.state.EventCard;
import engine.state.EventCardLocation;
import engine.state.Player;
import engine.state.PlayerId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The cards that lie open on the table, with their texts: everybody can read them, and they act on every order and battle. */
public final class CardsInPlay {

    private CardsInPlay() {
    }

    /** One indented line per open card of {@code p}: Leadership cards, technologies and Event cards that stay. */
    static String of(Board b, PlayerId p) {
        Player pl = b.player(p);
        Catalog catalog = b.catalog();
        Stream<String> leadership = pl.chosenLeadershipCards().stream().filter(id -> catalog.leadershipCards().containsKey(id))
                .sorted(Comparator.comparing(id -> catalog.leadershipCards().get(id).stage())).map(id -> {
                    LeadershipCardDef c = catalog.leadershipCards().get(id);
                    return "Leadership card " + c.printedName() + " (Stage " + c.stage() + (pl.leadershipCardsInPlayArea().contains(id) ? "" : ", no longer in play")
                            + "): " + line(c.cardText());
                });
        Stream<String> technologies = pl.playAreaTechnologies().stream().map(id -> catalog.cards().get(id)).filter(Objects::nonNull)
                .map(c -> "Technology in play " + c.printedName() + ": " + line(c.cardText())).sorted();
        Stream<String> events = b.state().eventCards().values().stream()
                .filter(c -> c.location() instanceof EventCardLocation.InPlayArea in && in.player().equals(p))
                .map(c -> catalog.eventCards().get(c.id())).map(c -> "Event card in play " + c.printedName() + ": " + line(c.cardText())).sorted();
        return Stream.concat(leadership, Stream.concat(technologies, events))
                .collect(Collectors.groupingBy(l -> l, LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream().map(e -> "  " + (e.getValue() > 1 ? e.getValue() + "x " : "") + e.getKey() + "\n").collect(Collectors.joining());
    }

    /** The Event cards that belong to nobody: "The End Draws Near". */
    static long endDrawsNear(Board b) {
        return b.state().eventCards().values().stream().filter(c -> c.location() instanceof EventCardLocation.InCommonPlayArea)
                .map(EventCard::id).map(b.catalog().eventCards()::get).filter(c -> c.kind() == EventCardKind.END_DRAWS_NEAR).count();
    }

    /** A card played in a battle, by what is printed on it: the ordinary Combat cards have no names. */
    public static String played(Catalog catalog, CardId id) {
        return switch (catalog.cards().get(id)) {
            case CardDef.TechnologyCard t -> t.techName();
            case CardDef.CombatCard.Standard s -> StaticPrefix.icons(s.matchingUnits(), catalog, true) + " card " + s.majorAttack() + "/" + s.majorHealth()
                    + " (minor " + s.minorAttack() + "/" + s.minorHealth() + ")";
            case CardDef.CombatCard.Reinforcement r -> "a reinforcement (" + line(r.cardText()) + ")";
        };
    }

    private static String line(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }
}
