package ai.brain.eval;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.board.ScenarioAims;
import engine.catalog.CardDef;
import engine.catalog.ResourceCardDef;
import engine.catalog.SpecialVictoryObjective;
import engine.query.RegroupingQuery;
import engine.query.ResourcePaymentQuery;
import engine.query.ScenarioQuery;
import engine.query.VariantQuery;
import engine.query.WinQuery;
import engine.state.Base;
import engine.state.CardId;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.ResourceCard;
import engine.state.ResourceCardId;
import engine.state.Unit;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The hand-written position score of docs/architecture.md §5.7, computed for one seat from a
 * {@link Board} (a redacted view, or a determinized state wrapped as one). Terms are reported
 * separately so tuning and tests can see what moved. Every rule the score exploits is read through
 * the engine's own queries: control ({@code CORE-BG-030}, {@code REGR-BG-110}), the victory
 * threshold ({@code WIN-BG-020}, {@code WIN-BG-110}), resource capacity ({@code RES-BG-050}),
 * Special Victory objectives ({@code WIN-BG-040}).
 */
public final class Evaluator {

    public record Score(double total, Map<String, Double> terms) {
    }

    /** A game won, or lost: more than any position. */
    private static final double GAME_OVER = 1000;

    /** What an opponent out of the game is worth where nothing else wins it. */
    private static final double ELIMINATION = 200;

    /** What being twice as close to the victory threshold as the best opponent is worth, times three. */
    private static final double RACE = 60;

    /** The conquest points per round that count for a side which controls none: there are cards that give some. */
    private static final double SLOWEST = 0.4;

    /** What a base is worth, as a share of the weight, on a planet it draws nothing from: units can be built there. */
    private static final double BARE_BASE = 0.4;

    /** Per resource the base draws; four of them make a full base. */
    private static final double PER_RESOURCE = 0.15;

    /** For a base in a conquest or strategic area: it holds the area even when its guards are gone ({@code CORE-BG-030}). */
    private static final double HOLDS_POINTS = 0.3;

    /** The strength of the guard that a full base pays for. */
    private static final double FULL_GUARD = 8;

    private final Weights w;

    public Evaluator(Weights w) {
        this.w = w;
    }

    /** The bundled (tuned when a weights resource exists) weights. */
    public Evaluator() {
        this(Weights.bundled());
    }

    public Score score(Board b, PlayerId seat) {
        Map<String, Double> terms = new LinkedHashMap<>();
        double own = ownTerms(b, seat, terms);
        double best = 0;
        double sum = 0;
        int out = 0;
        for (Player p : b.state().players().values()) {
            if (b.onOneTeam(p.id(), seat)) {
                continue;
            }
            if (WinQuery.isOut(b.state(), p.id())) {
                out++;
                continue;
            }
            double theirs = ownTerms(b, p.id(), new LinkedHashMap<>());
            best = Math.max(best, theirs);
            sum += theirs;
        }
        int opponents = Math.max(1, b.state().players().size() - 1);
        double paranoia = -w.paranoia() * best / opponents;
        if (b.wonByEliminationOnly()) {
            // Only what the others lose brings the win closer, so it counts as much as our own gain.
            paranoia = -sum / opponents;
            own += put(terms, "eliminations", ELIMINATION * out);
        }
        if (b.top().orElse(null) instanceof Frame.GameOverFrame over) {
            own += put(terms, "gameOver", over.winners().contains(seat) ? GAME_OVER : -GAME_OVER);
        }
        own += put(terms, "race", b.wonByPoints() ? RACE * race(b, seat) : 0);
        own += put(terms, "scenarioGoal", ScenarioAims.progress(b, seat));
        terms.put("paranoia", paranoia);
        return new Score(own + paranoia, terms);
    }

    /**
     * Who gets to the victory threshold first ({@code WIN-BG-020}, {@code WIN-BG-110}) if everybody
     * keeps the conquest areas he controls now ({@code REGR-BG-110}): from -1, an opponent is about
     * to, to 1, we are. An area taken from the leader counts twice, for us and against him.
     */
    static double race(Board b, PlayerId seat) {
        double theirs = Double.POSITIVE_INFINITY;
        for (Player p : b.state().players().values()) {
            if (!b.onOneTeam(p.id(), seat) && !WinQuery.isOut(b.state(), p.id())) {
                theirs = Math.min(theirs, roundsToWin(b, p.id()));
            }
        }
        double ours = roundsToWin(b, seat);
        return theirs == Double.POSITIVE_INFINITY ? 1 : (theirs - ours) / (theirs + ours);
    }

    /** How many rounds a worker, a base or a resource card got now goes on earning ({@code REGR-BG-100}): until somebody wins, four at the most. */
    private static double payingRounds(Board b) {
        return !b.wonByPoints() ? 1 : Math.min(4, b.state().players().values().stream().filter(p -> !WinQuery.isOut(b.state(), p.id()))
                .mapToDouble(p -> roundsToWin(b, p.id())).min().orElse(1));
    }

    /** At the least one round: points count at the round's end only. */
    private static double roundsToWin(Board b, PlayerId player) {
        int income = 0;
        for (PlayerId p : b.state().players().keySet()) {
            income += b.onOneTeam(p, player) ? RegroupingQuery.conquestPointsControlled(b.state(), b.catalog(), p) : 0;
        }
        int missing = WinQuery.normalVictoryThreshold(b.state(), b.catalog(), player) - b.conquestPoints(player);
        return Math.max(1, missing / Math.max(SLOWEST, income));
    }

    /**
     * What each base is worth, as a share of the weight: the first one is what keeps us going, any
     * other what its planet brings in. A resource area counts if we control it or nobody does and no
     * other base stands on the planet ({@code REGR-BG-070}, {@code REGR-BG-080}). The points of a
     * conquest area have terms of their own.
     */
    static Map<Base, Double> baseWorth(Board b, PlayerId seat) {
        Map<Base, Double> out = new LinkedHashMap<>();
        for (Base base : b.basesOf(seat)) {
            boolean sole = b.state().bases().values().stream()
                    .noneMatch(x -> x.planet().equals(base.planet()) && !x.id().owner().equals(seat));
            int drawn = 0;
            for (int a = 0; a < b.areaCount(base.planet()); a++) {
                if (b.controls(seat, base.planet(), a) || sole && b.isEmpty(base.planet(), a)) {
                    drawn += b.resourceOf(base.planet(), a).map(ResourceCardDef::capacity).orElse(0);
                }
            }
            out.put(base, Math.min(1, BARE_BASE + PER_RESOURCE * drawn + (b.paysByItself(base.planet(), base.areaIndex()) ? HOLDS_POINTS : 0)));
        }
        out.entrySet().stream().max(Map.Entry.comparingByValue()).ifPresent(e -> e.setValue(1.0));
        return out;
    }

    private double ownTerms(Board b, PlayerId seat, Map<String, Double> terms) {
        Player p = b.player(seat);
        if (p.eliminated()) {
            terms.put("eliminated", -1000.0);
            return -1000.0;
        }
        double total = 0;

        int threshold = WinQuery.normalVictoryThreshold(b.state(), b.catalog(), seat);
        int points = b.conquestPoints(seat);
        double cp = w.conquestPoints() * points * (1 + 2.0 * points / threshold);
        total += put(terms, "conquestPoints", cp);
        int income = RegroupingQuery.conquestPointsControlled(b.state(), b.catalog(), seat);
        total += put(terms, "conquestIncome", w.conquestIncome() * income * b.conquestPointValue() / 8.0);

        // What pays off later is worth less to a side whose time runs out, and its army more by comparison.
        double later = ScenarioAims.timeLeft(b, seat);
        int workers = p.workerPool().available() + p.workerPool().unavailable()
                + p.workerPool().working().values().stream().mapToInt(Integer::intValue).sum();
        int capacity = 0;
        for (ResourceCardId card : ResourcePaymentQuery.availableResourceCards(b.state(), b.catalog(), seat)) {
            capacity += ResourcePaymentQuery.capacityOf(b.state(), b.catalog(), card).orElse(0);
        }
        double rounds = payingRounds(b);
        total += put(terms, "workers", w.workers() * rounds * Math.min(workers, capacity + 2) * later);
        total += put(terms, "resourceCapacity", w.resourceCapacity() * rounds * capacity * later);
        total += put(terms, "territory", w.territory() * territory(b, seat) * later);
        // VAR-BW-200: in Survival a lost base never comes back, and the last one takes the player with it.
        Map<Base, Double> bases = baseWorth(b, seat);
        double founded = bases.values().stream().mapToDouble(Double::doubleValue).sum() * (b.wonByPoints() ? 0.5 + rounds / 4 : 1);
        total += put(terms, "bases", w.bases() * founded * (VariantQuery.survival(b.state()) ? 2 : 1) * later);

        double army = 0;
        Set<PlanetId> planets = new HashSet<>();
        for (Unit u : b.state().units().values()) {
            if (engine.query.UnitQuery.controllerOf(u).equals(seat) && u.location() instanceof engine.state.UnitLocation.InArea in) {
                army += b.strength(u.id());
                planets.add(in.planet());
            }
        }
        total += put(terms, "army", w.army() * army * (1 + later) / 2);

        ThreatMap threats = ThreatMap.forPlayer(b, seat);
        double garrison = 0;
        double exposed = 0;
        for (Base base : b.basesOf(seat)) {
            double here = 0;
            for (Unit u : b.unitsOf(seat, base.planet(), base.areaIndex())) {
                here += b.strength(u.id());
            }
            double threat = threats.at(base.planet()).strength();
            garrison += Math.min(here, Math.min(threat + 2, FULL_GUARD * bases.get(base)));
            if (threat > here) {
                exposed += 1;
            }
        }
        for (PlanetId planet : planets) {
            ThreatMap.Threat t = threats.at(planet);
            for (int a = 0; a < b.areaCount(planet); a++) {
                var units = b.unitsOf(seat, planet, a);
                if (units.size() == 1 && t.units() >= 2 && b.areaValue(planet, a) > 0) {
                    exposed += 0.5; // a lone unit facing two or more reachable enemies
                }
            }
        }
        total += put(terms, "garrison", w.garrison() * garrison * later);
        total += put(terms, "exposed", -w.exposedArea() * exposed * later);

        double development = p.buildingLevels().values().stream().mapToInt(Integer::intValue).sum()
                + p.moduleCounts().values().stream().mapToInt(Integer::intValue).sum()
                + p.playAreaTechnologies().size() * 0.5;
        total += put(terms, "development", w.development() * development * later);
        total += put(terms, "handQuality", w.handQuality() * handQuality(b, p));

        total += put(terms, "objective", w.objective() * objectiveProgress(b, seat));
        return total;
    }

    /**
     * What the areas the seat controls ({@code CORE-BG-030}) are worth before the score sees them
     * anywhere else: the printed capacity of every resource area whose card the seat does not hold
     * yet — the next Regrouping deals it once a base stands on the planet ({@code REGR-BG-070}),
     * and the unit standing there is what lets a Build found that base ({@code BLD-BG-120}) — and,
     * under Brood War, a strategic area at the reflex layer's worth for it ({@code SPO-BW-037}; {@link Board#STRATEGIC_AREA_VALUE}). Held cards and conquest areas are
     * scored by their own terms. Without this, a Mobilize that lands units on an expansion changes
     * nothing in the score at its own order's horizon, so the stance search saw only the garrison
     * the units left behind and preferred staying home (ui-browser#71).
     */
    static double territory(Board b, PlayerId seat) {
        double worth = 0;
        for (PlanetId planet : b.placedPlanets()) {
            for (int a = 0; a < b.areaCount(planet); a++) {
                if (!b.controls(seat, planet, a)) {
                    continue;
                }
                ResourceCard card = b.state().resourceCards().get(new ResourceCardId.AreaResourceCardId(planet, a));
                boolean held = card != null && card.owner().equals(Optional.of(seat));
                if (!held) {
                    worth += b.resourceOf(planet, a).map(ResourceCardDef::capacity).orElse(0);
                }
                if (b.broodWar() && b.area(planet, a).strategic()) {
                    worth += Board.STRATEGIC_AREA_VALUE;
                }
            }
        }
        return worth;
    }

    /** Best printed major value per card, summed — a cheap "how much can this hand hit". */
    static double handQuality(Board b, Player p) {
        double q = 0;
        for (CardId id : p.hand()) {
            CardDef def = b.catalog().cards().get(id);
            if (def instanceof CardDef.CombatCard.Standard st) {
                q += (st.majorAttack() + st.majorHealth()) / 4.0;
            } else if (def != null) {
                q += 1;
            }
        }
        return q;
    }

    /** Fraction of the faction's Special Victory objective achieved, in {@code [0, 1]}. */
    public static double objectiveProgress(Board b, PlayerId seat) {
        if (VariantQuery.galacticConquest(b.state()) || VariantQuery.specialVictoryCardsUnused(b.state())
                || ScenarioQuery.isScenario(b.state())) {
            return 0; // VAR-BG-010, VAR-BW-185, SCEN-BW-030: no Special Victory in this game
        }
        SpecialVictoryObjective objective = b.catalog().specialVictoryObjectives().get(b.faction(seat));
        if (objective == null) {
            return 0;
        }
        return switch (objective) {
            case SpecialVictoryObjective.AreasControlledAtLeast o -> {
                int n = 0;
                for (PlanetId planet : b.placedPlanets()) {
                    for (int a = 0; a < b.areaCount(planet); a++) {
                        boolean kind = switch (o.areaKind()) {
                            case RESOURCE -> b.resourceOf(planet, a).isPresent();
                            case CONQUEST_POINT -> b.area(planet, a).conquestPoints() > 0;
                        };
                        if (kind && b.controls(seat, planet, a)) {
                            n++;
                        }
                    }
                }
                yield Math.min(1.0, (double) n / o.count());
            }
            case SpecialVictoryObjective.BasesOnDistinctPlanetsAtLeast o ->
                    Math.min(1.0, (double) b.basesOf(seat).stream().map(Base::planet).distinct().count() / o.count());
            case SpecialVictoryObjective.FullyControlsDistinctPlanetsAtLeast o -> {
                int n = 0;
                for (PlanetId planet : b.placedPlanets()) {
                    boolean all = true;
                    for (int a = 0; a < b.areaCount(planet) && all; a++) {
                        all = b.controls(seat, planet, a);
                    }
                    if (all) {
                        n++;
                    }
                }
                yield Math.min(1.0, (double) n / o.count());
            }
            case SpecialVictoryObjective.ControlsMoreAreasThanEveryOpponent o -> {
                int mine = RegroupingQuery.controlledAreaCount(b.state(), b.catalog(), seat);
                int bestOther = 0;
                for (PlayerId other : b.state().players().keySet()) {
                    if (!b.onOneTeam(other, seat)) {
                        bestOther = Math.max(bestOther, RegroupingQuery.controlledAreaCount(b.state(), b.catalog(), other));
                    }
                }
                yield mine > bestOther ? 1.0 : (bestOther == 0 ? 0 : Math.min(0.9, (double) mine / (bestOther + 1)));
            }
        };
    }

    private static double put(Map<String, Double> terms, String name, double value) {
        terms.put(name, value);
        return value;
    }
}
