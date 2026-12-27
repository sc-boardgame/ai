package ai.brain.board;

import engine.catalog.AreaDef;
import engine.query.ScenarioQuery;
import engine.state.Base;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.Transport;
import engine.state.ScenarioItemPlace;
import engine.state.Unit;
import engine.view.RedactedOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.pcollections.PVector;

/**
 * Renders a {@link Board} as the compact text the console uses and the strategist reads
 * (docs/architecture.md §5.6.2): one block per planet with its areas (unit limit, conquest points,
 * resource), units by owner, bases, the order stack bottom-to-top, then one line per player.
 */
public final class BoardText {

    private BoardText() {
    }

    public static String render(Board b) {
        StringBuilder out = new StringBuilder();
        for (PlanetId planet : b.placedPlanets()) {
            out.append(planet.name());
            PVector<RedactedOrder> stack = b.view().orderStacks().get(planet);
            if (stack != null && !stack.isEmpty()) {
                out.append("  orders[");
                for (int i = 0; i < stack.size(); i++) {
                    out.append(i > 0 ? "," : "").append(stack.get(i).owner().leader());
                }
                out.append("]");
            }
            out.append("  next to: ").append(String.join(", ", b.adjacent(planet).stream().map(PlanetId::name).sorted().toList()));
            out.append('\n');
            for (int a = 0; a < b.areaCount(planet); a++) {
                AreaDef def = b.area(planet, a);
                out.append("  area ").append(a).append(" limit=").append(def.unitLimit());
                if (def.conquestPoints() > 0) {
                    out.append(" cp=").append(def.conquestPoints());
                }
                switch (def.restriction()) {
                    case FLYING_ONLY -> out.append(" flyers-only");
                    case GROUND_ONLY -> out.append(" ground-only");
                    default -> { }
                }
                if (def.strategic()) {
                    out.append(" strategic");
                }
                b.resourceOf(planet, a).ifPresent(r -> out.append(' ').append(r.type().name().toLowerCase()).append(r.capacity()));
                Map<String, Integer> byOwner = new TreeMap<>();
                for (Unit u : b.unitsIn(planet, a)) {
                    byOwner.merge(engine.query.UnitQuery.controllerOf(u).leader() + ":" + u.id().type().key(), 1, Integer::sum);
                }
                byOwner.forEach((k, n) -> out.append(' ').append(k).append('x').append(n));
                b.baseIn(planet, a).map(Base::id).ifPresent(id -> out.append(" base(").append(id.owner().leader()).append(')'));
                int area = a;
                b.state().installations().values().stream().filter(i -> i.planet().equals(planet) && i.areaIndex() == area)
                        .map(i -> " " + b.catalog().installations().get(i.id().type()).printedName() + "(" + i.id().owner().leader() + ")")
                        .sorted().forEach(out::append);
                b.state().scenarioItems().forEach((item, place) -> ScenarioQuery.areaOf(b.state(), item)
                        .filter(at -> at.planet().equals(planet) && at.areaIndex() == area)
                        .ifPresent(at -> out.append(' ').append(item).append(place instanceof ScenarioItemPlace.CarriedBy by
                                ? "(carried by " + by.unit().owner().leader() + "'s " + by.unit().type().key() + ")" : "(lies here)")));
                for (Unit u : b.unitsIn(planet, a)) {
                    u.heroFrom().ifPresent(card -> out.append(" hero(").append(card.faction()).append("'s ").append(u.id().type().key()).append(')'));
                }
                out.append('\n');
            }
        }
        Map<PlayerId, StringBuilder> transports = new LinkedHashMap<>();
        for (Transport t : b.state().transports().values()) {
            transports.computeIfAbsent(t.id().owner(), k -> new StringBuilder())
                    .append(' ').append(String.join("-", b.routePlanets(t.route()).stream().map(PlanetId::name).sorted().toList()));
        }
        for (PlayerId p : b.state().players().keySet().stream().sorted(java.util.Comparator.comparing(PlayerId::leader)).toList()) {
            var pl = b.player(p);
            out.append(p.leader()).append(' ').append(pl.faction()).append(" cp=").append(pl.conquestPoints())
                    .append(" workers=").append(pl.workerPool().available()).append('/')
                    .append(pl.workerPool().available() + pl.workerPool().unavailable()
                            + pl.workerPool().working().values().stream().mapToInt(Integer::intValue).sum())
                    .append(" hand=").append(b.view().handSizes().getOrDefault(p, pl.hand().size()))
                    .append(" bases=").append(b.basesOf(p).size())
                    .append(" transports:").append(transports.getOrDefault(p, new StringBuilder("-")))
                    .append('\n');
        }
        return out.toString();
    }
}
