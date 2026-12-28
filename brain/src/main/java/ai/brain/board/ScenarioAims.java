package ai.brain.board;

import engine.catalog.Faction;
import engine.catalog.ScenarioDef;
import engine.query.ScenarioQuery;
import engine.query.UnitQuery;
import engine.query.WinQuery;
import engine.state.Base;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.ScenarioItem;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import engine.state.Variant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * What a printed scenario asks of a side ({@code SCEN-BW-220}, {@code 230}, {@code 320}, {@code
 * 470}, {@code 520}), as areas worth being in and a score for how far along it is. Nothing here in any other game.
 */
public final class ScenarioAims {

    /** Standing there wins, or takes what the win needs. */
    private static final int TAKE = 20;
    /** The other side has to get there: ours to keep. */
    private static final int KEEP = 10;
    /** On the way to either. */
    private static final int HELPFUL = 6;
    /** One half of a goal that needs two things done. */
    private static final double HALF_THE_GOAL = 60;

    /** What the other team of the Quest wins with ({@code SCEN-BW-230}). */
    private static final double QUEST_POINTS = 20;
    /** What Arcturus Mengsk wins Trump Card with ({@code SCEN-BW-520}). */
    private static final double TRUMP_CARD_POINTS = 12;
    /** By this round two "The End Draws Near" have usually been played, which wins it for him too. */
    private static final double TRUMP_CARD_ROUNDS = 6;
    /** What a planet closer to Dylar IV is worth for the Psi Emitter; Jim Raynor starts three away. */
    private static final double EMITTER_STEP = 18;

    /** What a unit's strength counts for in the area itself, against its plain worth of one. */
    private static final double NEARNESS = 3;

    private static final PlanetId DYLAR_IV = new PlanetId("dylar_iv");
    private static final List<ScenarioItem> CRYSTALS = List.of(ScenarioItem.URAJ_CRYSTAL, ScenarioItem.KHALIS_CRYSTAL);

    private ScenarioAims() {
    }

    /** The areas {@code player}'s side wants to stand in, and how much it does. */
    static Map<UnitLocation.InArea, Integer> areas(Board b, PlayerId player) {
        Map<UnitLocation.InArea, Integer> out = new HashMap<>();
        Optional<ScenarioDef> def = ScenarioQuery.scenario(b.state());
        if (def.isEmpty() || b.faction(player) == null) {
            return out;
        }
        switch (def.get().variant()) {
            case EYE_OF_THE_STORM -> ScenarioQuery.overmindArea(b.state())
                    .ifPresent(area -> out.put(area, side(b, player, Faction.OVERMIND) ? KEEP : TAKE));
            case QUEST_FOR_URAJ_AND_KHALIS -> {
                boolean seeker = side(b, player, Faction.KERRIGAN);
                for (ScenarioItem crystal : CRYSTALS) {
                    Optional<UnitLocation.InArea> area = ScenarioQuery.areaOf(b.state(), crystal);
                    area.ifPresent(a -> out.merge(a, seeker && !ScenarioQuery.isHome(b.state(), player, crystal) ? TAKE : KEEP, Integer::max));
                }
                if (!seeker) {
                    heroes(b).forEach(a -> out.merge(a, TAKE, Integer::max));
                }
            }
            case DESPERATE_ALLIANCE -> {
                boolean raynor = b.faction(player) == Faction.RAYNOR;
                b.state().bases().values().stream()
                        .filter(base -> base.planet().equals(DYLAR_IV) && b.faction(base.id().owner()) == Faction.RAYNOR)
                        .forEach(base -> out.put(new UnitLocation.InArea(base.planet(), base.areaIndex()), raynor ? KEEP : TAKE));
                if (!raynor) {
                    heroes(b).forEach(a -> out.merge(a, TAKE, Integer::max));
                }
                // SCEN-BW-460: whoever holds the conquest point area of Dylar IV holds the bridge.
                for (int a = 0; a < b.areaCount(DYLAR_IV); a++) {
                    if (b.area(DYLAR_IV, a).conquestPoints() > 0) {
                        out.merge(new UnitLocation.InArea(DYLAR_IV, a), HELPFUL, Integer::max);
                    }
                }
            }
            case TRUMP_CARD -> trumpCard(b, b.faction(player), out);
            default -> { }
        }
        return out;
    }

    private static void trumpCard(Board b, Faction faction, Map<UnitLocation.InArea, Integer> out) {
        for (Base base : b.state().bases().values()) {
            UnitLocation.InArea area = new UnitLocation.InArea(base.planet(), base.areaIndex());
            if (base.planet().equals(DYLAR_IV) && b.faction(base.id().owner()) == Faction.MENGSK) {
                switch (faction) {
                    case MENGSK -> out.put(area, KEEP);
                    case RAYNOR -> out.put(area, TAKE);
                    default -> { }
                }
            } else if (b.faction(base.id().owner()) == Faction.OVERMIND && faction != Faction.RAYNOR && faction != Faction.MENGSK) {
                out.put(area, faction == Faction.ALDARIS ? TAKE : KEEP);
            }
        }
        if (faction == Faction.ALDARIS) {
            // SCEN-BW-580: a base falls only once no unit of the Overmind is left on its planet.
            b.basesOf(ScenarioQuery.UNPLAYED_OVERMIND).stream()
                    .flatMap(base -> b.unitsOf(ScenarioQuery.UNPLAYED_OVERMIND, base.planet()).stream()).flatMap(u -> u.inArea().stream()).forEach(a -> out.merge(a, TAKE, Integer::max));
        }
        if (faction == Faction.RAYNOR || faction == Faction.ALDARIS) {
            // What pays Arcturus Mengsk his twelve points.
            PlayerId mengsk = ScenarioQuery.playerOf(b.state(), Faction.MENGSK).orElseThrow();
            b.placedPlanets().stream().flatMap(p -> every(b, p).stream())
                    .filter(a -> b.area(a.planet(), a.areaIndex()).conquestPoints() > 0 && b.controls(mengsk, a.planet(), a.areaIndex()))
                    .forEach(a -> out.putIfAbsent(a, HELPFUL));
        }
        if (faction == Faction.OVERMIND && ScenarioQuery.isPsiEmitterDeployed(b.state())) {
            every(b, DYLAR_IV).forEach(a -> out.put(a, TAKE));
            every(b, ScenarioQuery.TORUS).forEach(a -> out.put(a, HELPFUL));
        }
    }

    private static List<UnitLocation.InArea> every(Board b, PlanetId planet) {
        return IntStream.range(0, b.areaCount(planet)).mapToObj(a -> new UnitLocation.InArea(planet, a)).toList();
    }

    static int worth(Board b, PlayerId player, PlanetId planet, int areaIndex) {
        return areas(b, player).getOrDefault(new UnitLocation.InArea(planet, areaIndex), 0);
    }

    /** How near {@code player}'s side is to its goal, and the other side to its own, in the evaluator's points. */
    public static double progress(Board b, PlayerId player) {
        Optional<ScenarioDef> def = ScenarioQuery.scenario(b.state());
        if (def.isEmpty()) {
            return 0;
        }
        // What brings the others closer to theirs, such as a hero of ours in their reach, takes as much away from us.
        double score = approach(b, player) - exposed(b, player) - b.state().players().keySet().stream()
                .filter(p -> !b.onOneTeam(p, player) && !WinQuery.isOut(b.state(), p))
                .mapToDouble(p -> approach(b, p) - exposed(b, p)).max().orElse(0);
        if (def.get().variant() == Variant.QUEST_FOR_URAJ_AND_KHALIS) {
            double seekers = CRYSTALS.stream().mapToDouble(c -> brought(b, c)).sum() - HALF_THE_GOAL * (2 - heroes(b).size());
            score += side(b, player, Faction.KERRIGAN) ? seekers : -seekers;
        }
        if (def.get().variant() == Variant.TRUMP_CARD) {
            double emitter = emitter(b);
            double razed = HALF_THE_GOAL * (2 - b.basesOf(ScenarioQuery.UNPLAYED_OVERMIND).size());
            score += (side(b, player, Faction.RAYNOR) ? emitter : -emitter) + (b.faction(player) == Faction.ALDARIS ? razed : -razed);
        }
        return score;
    }

    /** What the Psi Emitter's place is worth to Jim Raynor: more with each step to Dylar IV, where it calls the Zerg; nothing once he fell on the way. */
    private static double emitter(Board b) {
        if (ScenarioQuery.isPsiEmitterDeployed(b.state())) {
            // Each unit on Torus can win the game with the next Mobilize order.
            return 4 * EMITTER_STEP + 20 * Math.min(3, b.unitsOf(ScenarioQuery.UNPLAYED_OVERMIND, ScenarioQuery.TORUS).size());
        }
        return carrier(b, ScenarioItem.PSI_EMITTER).flatMap(Unit::inArea).map(a -> EMITTER_STEP * Math.max(0, 4 - stepsHome(b, b.me(), a))).orElse(0.0);
    }

    /** How strong {@code player}'s side is in and near the areas it wants to stand in. */
    private static double approach(Board b, PlayerId player) {
        double score = 0;
        for (Map.Entry<UnitLocation.InArea, Integer> aim : areas(b, player).entrySet()) {
            Map<PlanetId, Integer> distance = distances(b, aim.getKey().planet());
            double near = 0;
            for (Unit u : b.state().units().values()) {
                Optional<UnitLocation.InArea> at = u.inArea();
                if (at.isPresent() && b.onOneTeam(UnitQuery.controllerOf(u), player)) {
                    int steps = distance.getOrDefault(at.get().planet(), 9) + (at.get().equals(aim.getKey()) ? 0 : 1);
                    near += b.strength(u.id()) / (1 + steps);
                }
            }
            score += near * aim.getValue() / TAKE;
        }
        return score * NEARNESS * urgency(b, player);
    }

    /** What is missing in the areas {@code player}'s side must hold, against all who can gather there within a round. */
    private static double exposed(Board b, PlayerId player) {
        double missing = 0;
        for (UnitLocation.InArea area : keeps(b, player)) {
            Map<PlanetId, Integer> distance = distances(b, area.planet());
            double here = 0;
            List<Double> threats = new ArrayList<>();
            for (Unit u : b.state().units().values()) {
                Optional<UnitLocation.InArea> at = u.inArea();
                boolean ours = b.onOneTeam(UnitQuery.controllerOf(u), player);
                if (at.isPresent() && ours && at.get().equals(area)) {
                    here += b.strength(u.id());
                } else if (at.isPresent() && !ours && distance.getOrDefault(at.get().planet(), 9) <= 2) {
                    threats.add(b.strength(u.id()) / Math.max(1, distance.get(at.get().planet())));
                }
            }
            // MOB-BG-090: an attack may bring two units more than the area holds.
            double threat = threats.stream().sorted(Comparator.reverseOrder())
                    .limit(b.area(area.planet(), area.areaIndex()).unitLimit() + 2L).mapToDouble(d -> d).sum();
            missing += threat <= here ? 0 : (threat - here) / threat;
        }
        return missing * HALF_THE_GOAL;
    }

    /** The areas the player's side has to keep the others out of. */
    public static List<UnitLocation.InArea> keeps(Board b, PlayerId player) {
        return areas(b, player).entrySet().stream().filter(e -> e.getValue() == KEEP).map(Map.Entry::getKey)
                .sorted(Comparator.comparing((UnitLocation.InArea a) -> a.planet().name()).thenComparing(UnitLocation.InArea::areaIndex)).toList();
    }

    /** Rises to three for a side whose time runs out. */
    private static double urgency(Board b, PlayerId player) {
        return 3 - 2 * timeLeft(b, player);
    }

    /** The share of the game still ahead of a side that has to win within so many rounds ({@code SCEN-BW-050}) or before the others have their points; 1 for everybody else. */
    public static double timeLeft(Board b, PlayerId player) {
        Optional<ScenarioDef> def = ScenarioQuery.scenario(b.state());
        if (def.isPresent() && def.get().variant() == Variant.QUEST_FOR_URAJ_AND_KHALIS && side(b, player, Faction.KERRIGAN)) {
            PlayerId other = ScenarioQuery.playerOf(b.state(), Faction.MENGSK).orElseThrow();
            return Math.max(0, 1 - b.conquestPoints(other) / QUEST_POINTS);
        }
        if (def.isPresent() && def.get().variant() == Variant.TRUMP_CARD && b.faction(player) != Faction.MENGSK) {
            PlayerId mengsk = ScenarioQuery.playerOf(b.state(), Faction.MENGSK).orElseThrow();
            return Math.max(0, Math.min(1 - b.conquestPoints(mengsk) / TRUMP_CARD_POINTS, 1 - (b.state().flow().round() - 1) / TRUMP_CARD_ROUNDS));
        }
        if (def.isEmpty() || def.get().rounds() == 0
                || side(b, player, def.get().variant() == Variant.DESPERATE_ALLIANCE ? Faction.RAYNOR : Faction.OVERMIND)) {
            return 1;
        }
        return Math.max(0, def.get().rounds() + 1.0 - b.state().flow().round()) / def.get().rounds();
    }

    /** Whether a side that has to win in time is past the middle of it: from here on it goes for the goal and leaves its bases alone. */
    public static boolean lastChance(Board b, PlayerId player) {
        return timeLeft(b, player) < 0.5;
    }

    /** What the crystal's place is worth to those who seek it: most at home, something in their hands, more the closer. */
    private static double brought(Board b, ScenarioItem crystal) {
        PlayerId seeker = ScenarioQuery.playerOf(b.state(), Faction.KERRIGAN).orElseThrow();
        if (ScenarioQuery.isHome(b.state(), seeker, crystal)) {
            return HALF_THE_GOAL;
        }
        boolean carried = carrier(b, crystal).filter(u -> b.onOneTeam(UnitQuery.controllerOf(u), seeker)).isPresent();
        return carried ? 20 + 20 / (1 + ScenarioQuery.areaOf(b.state(), crystal).map(a -> stepsHome(b, seeker, a)).orElse(9.0)) : 0;
    }

    private static Optional<Unit> carrier(Board b, ScenarioItem item) {
        return b.state().units().values().stream()
                .filter(u -> b.state().scenarioItems().get(item) instanceof engine.state.ScenarioItemPlace.CarriedBy by && by.unit().equals(u.id()))
                .findFirst();
    }

    /** Whether {@code player} wins with {@code faction}. */
    private static boolean side(Board b, PlayerId player, Faction faction) {
        return ScenarioQuery.playerOf(b.state(), faction).filter(p -> b.onOneTeam(p, player)).isPresent();
    }

    private static List<UnitLocation.InArea> heroes(Board b) {
        return b.state().units().values().stream().filter(u -> u.heroFrom().isPresent()).flatMap(u -> u.inArea().stream()).toList();
    }

    // ---- crystals and the Psi Emitter ----------------------------------------------------------

    /** Whether an item belongs in the area: with a base of our side, for the seekers one on Antiga Prime or Tarsonis; the Psi Emitter on Dylar IV. */
    static boolean belongs(Board b, PlayerId player, PlanetId planet, int areaIndex) {
        if (ScenarioQuery.isTrumpCard(b.state())) {
            return planet.equals(DYLAR_IV);
        }
        boolean base = b.baseIn(planet, areaIndex).filter(x -> b.onOneTeam(x.id().owner(), player)).isPresent();
        return base && (!side(b, player, Faction.KERRIGAN) || planet.name().equals("antiga_prime") || planet.name().equals("tarsonis"));
    }

    /** Whether picking the item up helps us: not where it lies safe already. */
    public static boolean wants(Board b, ScenarioItem item) {
        return ScenarioQuery.areaOf(b.state(), item).filter(a -> !belongs(b, b.me(), a.planet(), a.areaIndex())).isPresent();
    }

    /** Planets between the area and the nearest one an item belongs in; one more for the last step on its planet. */
    static double stepsHome(Board b, PlayerId player, UnitLocation.InArea from) {
        if (belongs(b, player, from.planet(), from.areaIndex())) {
            return 0;
        }
        Map<PlanetId, Integer> distance = distances(b, from.planet());
        if (ScenarioQuery.isTrumpCard(b.state())) {
            return distance.getOrDefault(DYLAR_IV, 9);
        }
        return b.state().bases().values().stream()
                .filter(x -> belongs(b, player, x.planet(), x.areaIndex()))
                .mapToInt(x -> distance.getOrDefault(x.planet(), 9)).min().orElse(9) + 0.5;
    }

    /** How many steps closer to home the unit's item gets by that move; 0 for a unit that carries none. */
    public static double bringsHome(Board b, UnitId unit, PlanetId planet, int areaIndex) {
        Unit u = b.state().units().get(unit);
        if (u == null || u.inArea().isEmpty() || !ScenarioQuery.carriesItem(b.state(), unit)) {
            return 0;
        }
        return stepsHome(b, b.me(), u.inArea().get()) - stepsHome(b, b.me(), new UnitLocation.InArea(planet, areaIndex));
    }

    /** Where our units have an item, or stand over one, that is not home yet. */
    public static List<UnitLocation.InArea> inOurHands(Board b) {
        return b.state().scenarioItems().keySet().stream().filter(item -> wants(b, item))
                .flatMap(item -> ScenarioQuery.areaOf(b.state(), item).stream())
                .filter(a -> b.controls(b.me(), a.planet(), a.areaIndex())).distinct()
                .sorted(Comparator.comparing(a -> a.planet().name())).toList();
    }

    /** The areas an item of ours belongs in. */
    public static List<UnitLocation.InArea> homes(Board b) {
        if (ScenarioQuery.isTrumpCard(b.state())) {
            // Any area of Dylar IV will do: where the fewest wait.
            return every(b, DYLAR_IV).stream().min(Comparator.comparingInt(a -> b.enemyUnitsIn(a.planet(), a.areaIndex()).size())).stream().toList();
        }
        return b.state().bases().values().stream().map(x -> new UnitLocation.InArea(x.planet(), x.areaIndex()))
                .filter(a -> belongs(b, b.me(), a.planet(), a.areaIndex()))
                .sorted(Comparator.comparing(a -> a.planet().name())).toList();
    }

    // ---- the map -------------------------------------------------------------------------------

    /** The planets our side should be moving towards: those with an area to take. */
    public static List<PlanetId> destinations(Board b) {
        return areas(b, b.me()).entrySet().stream().filter(e -> e.getValue() == TAKE).map(e -> e.getKey().planet()).distinct()
                .sorted(Comparator.comparing(PlanetId::name)).toList();
    }

    /** The areas of {@code planet} to take. */
    public static List<Integer> toTake(Board b, PlanetId planet) {
        return areas(b, b.me()).entrySet().stream().filter(e -> e.getValue() == TAKE && e.getKey().planet().equals(planet))
                .map(e -> e.getKey().areaIndex()).sorted().toList();
    }

    /** Routes from {@code from} to every planet that can be reached at all. */
    public static Map<PlanetId, Integer> distances(Board b, PlanetId from) {
        Map<PlanetId, Integer> out = new HashMap<>(Map.of(from, 0));
        Deque<PlanetId> open = new ArrayDeque<>(List.of(from));
        while (!open.isEmpty()) {
            PlanetId at = open.poll();
            for (PlanetId next : b.adjacent(at)) {
                if (out.putIfAbsent(next, out.get(at) + 1) == null) {
                    open.add(next);
                }
            }
        }
        return out;
    }
}
