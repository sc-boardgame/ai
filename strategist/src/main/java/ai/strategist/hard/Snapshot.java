package ai.strategist.hard;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.seat.SeatMemory;
import engine.catalog.Catalog;
import engine.catalog.EventCardDef;
import engine.catalog.EventCardKind;
import engine.catalog.Stage;
import engine.query.ResourcePaymentQuery;
import engine.query.UnitQuery;
import engine.state.Base;
import engine.state.EventCard;
import engine.state.EventCardLocation;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.ResourceCardId;
import engine.state.Unit;
import engine.view.RedactedOrder;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.pcollections.PVector;

/**
 * What the Hard seat remembers of the last view it saw, as plain data (docs/architecture.md
 * §5.11): the surprise detectors and the contingency facts are computed by diffing two of these.
 * Per planet: our units, enemy units, the reachable enemy force, whether an enemy token is in the
 * stack and whether one sits on top of ours; our bases; everyone's conquest points; our resource
 * cards; the End-Draws-Near count and the Event-deck stage.
 */
public record Snapshot(
        long seq,
        int round,
        Map<String, Integer> ownUnits,
        Map<String, Integer> enemyUnits,
        Map<String, Double> threat,
        Set<String> enemyOrderPlanets,
        Set<String> coveredPlanets,
        Set<String> ownBasePlanets,
        Map<String, Integer> conquestPoints,
        int ownResourceCards,
        int endDrawsNear,
        int stage) {

    public Snapshot {
        ownUnits = Map.copyOf(ownUnits);
        enemyUnits = Map.copyOf(enemyUnits);
        threat = Map.copyOf(threat);
        enemyOrderPlanets = Set.copyOf(enemyOrderPlanets);
        coveredPlanets = Set.copyOf(coveredPlanets);
        ownBasePlanets = Set.copyOf(ownBasePlanets);
        conquestPoints = Map.copyOf(conquestPoints);
    }

    public static Snapshot of(Board b, SeatMemory memory, Catalog catalog, long seq) {
        PlayerId me = b.me();
        Map<String, Integer> own = new HashMap<>();
        Map<String, Integer> enemy = new HashMap<>();
        Map<String, Double> threat = new HashMap<>();
        Set<String> enemyOrders = new HashSet<>();
        Set<String> covered = new HashSet<>();
        ThreatMap threats = ThreatMap.forPlayer(b, me);
        for (PlanetId p : b.placedPlanets()) {
            int mine = 0;
            int theirs = 0;
            for (Unit u : b.unitsOn(p)) {
                if (UnitQuery.controllerOf(u).equals(me)) {
                    mine++;
                } else {
                    theirs++;
                }
            }
            own.put(p.name(), mine);
            enemy.put(p.name(), theirs);
            threat.put(p.name(), threats.at(p).strength());
            PVector<RedactedOrder> stack = b.view().orderStacks().get(p);
            if (stack != null && !stack.isEmpty()) {
                boolean ours = false;
                boolean enemyAboveOurs = false;
                for (RedactedOrder o : stack) {
                    if (o.owner().equals(me)) {
                        ours = true;
                    } else {
                        enemyOrders.add(p.name());
                        if (ours) {
                            enemyAboveOurs = true;
                        }
                    }
                }
                if (enemyAboveOurs) {
                    covered.add(p.name());
                }
            }
        }
        Set<String> bases = new HashSet<>();
        for (Base base : b.basesOf(me)) {
            bases.add(base.planet().name());
        }
        Map<String, Integer> cp = new HashMap<>();
        for (PlayerId p : b.state().players().keySet()) {
            cp.put(p.leader(), b.conquestPoints(p));
        }
        int cards = 0;
        for (ResourceCardId c : ResourcePaymentQuery.availableResourceCards(b.state(), catalog, me)) {
            if (c instanceof ResourceCardId.AreaResourceCardId) {
                cards++;
            }
        }
        int edn = 0;
        Stage stage = Stage.I;
        for (EventCard c : b.state().eventCards().values()) {
            EventCardDef def = catalog.eventCards().get(c.id());
            if (!(c.location() instanceof EventCardLocation.DrawnUnread) && def.stage().compareTo(stage) > 0) {
                stage = def.stage();
            }
            if (c.location() instanceof EventCardLocation.InCommonPlayArea && def.kind() == EventCardKind.END_DRAWS_NEAR) {
                edn++;
            }
        }
        return new Snapshot(seq, memory.round(), own, enemy, threat, enemyOrders, covered, bases, cp, cards, edn, stage.ordinal() + 1);
    }

    /** Planets we hold: a base or a unit of ours. */
    public Set<String> heldPlanets() {
        Set<String> out = new HashSet<>(ownBasePlanets);
        ownUnits.forEach((p, n) -> {
            if (n > 0) {
                out.add(p);
            }
        });
        return out;
    }
}
