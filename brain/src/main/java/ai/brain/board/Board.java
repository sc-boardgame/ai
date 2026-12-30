package ai.brain.board;

import engine.catalog.AreaDef;
import engine.catalog.Catalog;
import engine.catalog.EventCardEffect;
import engine.catalog.Faction;
import engine.catalog.PlanetDef;
import engine.catalog.PlanetDefId;
import engine.catalog.ResourceCardDef;
import engine.catalog.ScenarioDef;
import engine.catalog.UnitDef;
import engine.query.AreaRestrictionQuery;
import engine.query.ConstructionQuery;
import engine.query.EventCardTurnQuery;
import engine.query.OrderPlacementQuery;
import engine.query.RegroupingQuery;
import engine.query.ScenarioQuery;
import engine.query.SpecialOrderQuery;
import engine.query.UnitDefQuery;
import engine.query.UnitQuery;
import engine.query.VariantQuery;
import engine.query.WinQuery;
import engine.state.Base;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.NavigationRoute;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.ResourceCardId;
import engine.state.RouteId;
import engine.state.Transport;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import engine.view.PlayerView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Read-only conveniences over a {@link PlayerView} plus the {@link Catalog}, used by every reflex
 * policy and the evaluator. Every predicate that is a rule delegates to the engine's own
 * {@code engine.query} classes, so the bot never re-derives a rule (docs/implementation-plan.md §1).
 */
public final class Board {

    private final PlayerView view;
    private final Catalog catalog;

    public Board(PlayerView view, Catalog catalog) {
        this.view = view;
        this.catalog = catalog;
    }

    public PlayerView view() {
        return view;
    }

    public GameState state() {
        return view.state();
    }

    public Catalog catalog() {
        return catalog;
    }

    public PlayerId me() {
        return view.player();
    }

    public Player mine() {
        return state().players().get(me());
    }

    public Player player(PlayerId id) {
        return state().players().get(id);
    }

    public boolean broodWar() {
        return state().ruleset().broodWar();
    }

    public Faction faction(PlayerId id) {
        return player(id).faction();
    }

    public Optional<Frame> top() {
        return state().flow().stack().isEmpty() ? Optional.empty() : Optional.of(state().flow().stack().get(0));
    }

    /** Whether {@code player} is us or, under Team Play, our teammate ({@code RuleId.VAR_BG_080}). */
    public boolean friendly(PlayerId player) {
        return onOneTeam(me(), player);
    }

    /** {@code player}'s teammate under Team Play, if he has one. */
    public Optional<PlayerId> teammate(PlayerId player) {
        return VariantQuery.teamOf(state(), player).stream().filter(p -> !p.equals(player)).findFirst();
    }

    /** Whether the two are the same player, teammates, or the Overmind nobody plays and Jim Raynor, who wins through him ({@code SCEN-BW-520}). */
    public boolean onOneTeam(PlayerId a, PlayerId b) {
        return a.equals(b) || VariantQuery.areTeammates(state(), a, b) || decidesFor(a, b) || decidesFor(b, a);
    }

    /** Whether {@code player} decides for the Overmind nobody plays ({@code SCEN-BW-550}). */
    private boolean decidesFor(PlayerId player, PlayerId overmind) {
        return ScenarioQuery.isUnplayedOvermind(state(), overmind) && faction(player) == Faction.RAYNOR;
    }

    /** Whether our units may go there at all: never where a teammate ({@code RuleId.VAR_BG_080}) or, for Jim Raynor, the Overmind stands. */
    public boolean mayEnter(PlanetId planet, int areaIndex) {
        return !VariantQuery.isHeldByTeammate(state(), me(), planet, areaIndex)
                && !ScenarioQuery.isOvermindsArea(state(), me(), planet, areaIndex);
    }

    /** Opponents still in the game. */
    public List<PlayerId> opponents() {
        return state().players().values().stream()
                .filter(p -> !friendly(p.id()) && !WinQuery.isOut(state(), p.id()))
                .map(Player::id)
                .sorted(java.util.Comparator.comparing(PlayerId::leader))
                .toList();
    }

    /**
     * {@code RuleId.MOD_BG_060}: whether an enemy base with Air Support keeps our transports out of
     * the area. Units may still land in another area of the planet and walk in with a later Mobilize
     * ({@code RuleId.MOD_BG_070}).
     */
    public boolean closedToTransports(PlanetId planet, int areaIndex) {
        return ConstructionQuery.blockedByLimitedOrbitalDefense(state(), me(), planet, areaIndex);
    }

    /** {@code RuleId.MOD_BW_140}: whether we may land on such a base all the same, at the price of the transports used. */
    public boolean hasOffensiveModule() {
        return ConstructionQuery.offensiveModuleOwned(mine());
    }

    // --- planets and areas ---------------------------------------------------------------------

    public PlanetDef planetDef(PlanetId planet) {
        return catalog.planets().get(new PlanetDefId(planet.name()));
    }

    public int areaCount(PlanetId planet) {
        return planetDef(planet).areas().size();
    }

    public AreaDef area(PlanetId planet, int areaIndex) {
        return planetDef(planet).areas().get(areaIndex);
    }

    public Optional<ResourceCardDef> resourceOf(PlanetId planet, int areaIndex) {
        return Optional.ofNullable(catalog.resourceCards().get(new ResourceCardId.AreaResourceCardId(planet, areaIndex)));
    }

    /** Planets on the table (not still in a player's hand during Setup). */
    public Set<PlanetId> placedPlanets() {
        return state().planets().values().stream()
                .filter(p -> p.inPlayerHand().isEmpty())
                .map(p -> p.id())
                .collect(Collectors.toCollection(() -> new TreeSet<>(java.util.Comparator.comparing(PlanetId::name))));
    }

    /** {@code RuleId.CORE_BG_050}: planets connected to {@code planet} by any navigation route. */
    public Set<PlanetId> adjacent(PlanetId planet) {
        return OrderPlacementQuery.adjacentPlanets(state(), planet);
    }

    /** {@code RuleId.CORE_BG_030} via the engine's own control predicate. */
    public boolean controls(PlayerId player, PlanetId planet, int areaIndex) {
        return RegroupingQuery.controlsArea(state(), player, planet, areaIndex);
    }

    public boolean isEmpty(PlanetId planet, int areaIndex) {
        return RegroupingQuery.isEmptyArea(state(), planet, areaIndex);
    }

    /** {@code RuleId.PLAN_BG_040}: where {@code player} may place an order. */
    public boolean mayPlaceOrder(PlayerId player, PlanetId planet) {
        return OrderPlacementQuery.mayPlaceOrder(state(), player, planet);
    }

    public boolean hasPresence(PlayerId player, PlanetId planet) {
        return OrderPlacementQuery.hasFriendlyPresence(state(), player, planet);
    }

    // --- Brood War's Special Order Pool (SPO-BW-035 / SPO-BW-037) --------------------------------

    /**
     * {@code RuleId.SPO_BW_037}: whether {@code player} controls a strategic (gold hexagon) area of
     * {@code planet}. Every order he executes there is treated as special, and a gold token
     * executed there never enters his Special Order Pool.
     */
    public boolean controlsStrategicAreaOn(PlayerId player, PlanetId planet) {
        return SpecialOrderQuery.controlsStrategicAreaOn(state(), catalog, player, planet);
    }

    /**
     * {@code RuleId.SPO_BW_035}: how many special orders we may still execute before our Special
     * Order Pool is full — R&D modules less the tokens already in the pool. Zero means a gold token
     * we reveal this round can only be traded for an Event card ({@code EXEC-BG-050}), except on a
     * planet where we control a strategic area, so placing one elsewhere is a wasted order.
     */
    public int specialOrderPoolRoom() {
        return SpecialOrderQuery.poolCapacity(state(), catalog, me()) - SpecialOrderQuery.poolSize(state(), me());
    }

    /** Whether an Event card with this effect lies in play in front of us, to be used when its moment comes. */
    public boolean hasInPlay(Class<? extends EventCardEffect> effect) {
        return EventCardTurnQuery.heldInPlayAreaCardWithEffect(state(), catalog, me(), effect).isPresent();
    }

    /** Our workers on Resource cards: what Double Time brings back. */
    public int workersAtWork() {
        return mine().workerPool().working().values().stream().mapToInt(Integer::intValue).sum();
    }

    /**
     * What controlling a strategic area is worth: {@code SPO-BW-037} promotes every order its
     * holder executes on that planet to a special one and exempts it from the Special Order Pool.
     * Below a conquest point, which pays toward the score that actually ends the game.
     */
    public static final int STRATEGIC_AREA_VALUE = 6;

    /** Galactic Conquest and Survival: no points, no Special Victory, only the last one standing wins. */
    public boolean wonByEliminationOnly() {
        return VariantQuery.galacticConquest(state()) || VariantQuery.survival(state());
    }

    /** Whether conquest points and "The End Draws Near" can end the game the normal way. */
    public boolean wonByPoints() {
        return !wonByEliminationOnly() && !ScenarioQuery.isScenario(state());
    }

    /**
     * What one printed conquest point of an area is worth to hold: most of all where it counts
     * towards victory, about two resources where it pays a resource token instead (Survival, {@code
     * RuleId.VAR_BW_200}, and two scenarios, {@code RuleId.SCEN_BW_110}), nothing where we gain none
     * (Galactic Conquest, {@code RuleId.VAR_BG_010}).
     */
    public int conquestPointValue() {
        if (VariantQuery.survival(state())) {
            return 2;
        }
        Optional<ScenarioDef> scenario = ScenarioQuery.scenario(state());
        if (scenario.isPresent() && !scenario.get().gainConquestPoints().contains(faction(me()))) {
            return scenario.get().tokensForConquestPoints() ? 2 : 0;
        }
        return VariantQuery.galacticConquest(state()) ? 0 : 8;
    }

    /** What a scenario's own goal makes our standing in the area worth; 0 in any other game. */
    public int goalWorth(PlanetId planet, int areaIndex) {
        return ScenarioAims.worth(this, me(), planet, areaIndex);
    }

    /** Whether holding the area earns something by itself: a conquest point that counts, a strategic area, or a scenario's goal. */
    public boolean paysByItself(PlanetId planet, int areaIndex) {
        AreaDef def = area(planet, areaIndex);
        return def.conquestPoints() * conquestPointValue() > 0 || broodWar() && def.strategic() || goalWorth(planet, areaIndex) > 0;
    }

    /**
     * A cheap static worth of an area. Conquest points dominate: a controlled conquest area pays
     * every Regrouping ({@code REGR-BG-110}) toward the only score that ends the game
     * ({@code WIN-BG-020}), while a resource area only raises what a Build can spend. Brood War's
     * three strategic areas print neither — {@code bw_planets.csv} gives Erebus Station 1, Gehenna
     * Station 0 and Hydrax 3 no conquest point and no resource — so without
     * {@link #STRATEGIC_AREA_VALUE} they score zero and the bot would never move a unit onto one.
     */
    public int areaValue(PlanetId planet, int areaIndex) {
        AreaDef def = area(planet, areaIndex);
        int resources = resourceOf(planet, areaIndex).map(ResourceCardDef::capacity).orElse(0);
        int strategic = broodWar() && def.strategic() ? STRATEGIC_AREA_VALUE : 0;
        return def.conquestPoints() * conquestPointValue() + resources + strategic + goalWorth(planet, areaIndex);
    }

    /**
     * What a unit of ours <em>standing</em> in {@code areaIndex} earns beyond what we would get
     * anyway — the reason to move one there, or to keep one there. Conquest points need a unit
     * (or base) present at Regrouping ({@code REGR-BG-110} pays only controlled areas, {@code
     * CORE-BG-030}), as does a strategic area's promotion of orders ({@code SPO-BW-037}). A resource area
     * is different: its card is dealt to the sole base owner on the planet whether or not a unit
     * stands there ({@code REGR-BG-080}) and kept as long as no enemy enters it ({@code
     * REGR-BG-040}), so on a planet where only we have a base and no enemy is around, a unit on a
     * resource area adds nothing — moving one there, or moving the last one away, changes no
     * income. With no base of ours on the planet, or an enemy base or enemy units there, the unit
     * is what holds the area ({@code REGR-BG-070}, {@code BLD-BG-120}) and the whole
     * {@link #areaValue} stands.
     */
    public int standingWorth(PlanetId planet, int areaIndex) {
        AreaDef def = area(planet, areaIndex);
        int worth = def.conquestPoints() * conquestPointValue() + (broodWar() && def.strategic() ? STRATEGIC_AREA_VALUE : 0)
                + goalWorth(planet, areaIndex);
        boolean settled = baseOf(me(), planet).isPresent() && !hasEnemyBaseOn(planet) && enemyUnitsOn(planet).isEmpty();
        if (!settled) {
            worth += resourceOf(planet, areaIndex).map(ResourceCardDef::capacity).orElse(0);
        }
        return worth;
    }

    public int planetValue(PlanetId planet) {
        int total = 0;
        for (int i = 0; i < areaCount(planet); i++) {
            total += areaValue(planet, i);
        }
        return total;
    }

    // --- units, bases, transports --------------------------------------------------------------

    public List<Unit> unitsOn(PlanetId planet) {
        List<Unit> out = new ArrayList<>();
        for (Unit u : state().units().values()) {
            if (u.location() instanceof UnitLocation.InArea in && in.planet().equals(planet)) {
                out.add(u);
            }
        }
        out.sort(java.util.Comparator.comparing(u -> u.id().toString()));
        return out;
    }

    public List<Unit> unitsIn(PlanetId planet, int areaIndex) {
        return unitsOn(planet).stream()
                .filter(u -> ((UnitLocation.InArea) u.location()).areaIndex() == areaIndex)
                .toList();
    }

    /** Units controlled by {@code player} (mind control counts, {@code RuleId.KEY_BW_260}). */
    public List<Unit> unitsOf(PlayerId player, PlanetId planet, int areaIndex) {
        return unitsIn(planet, areaIndex).stream().filter(u -> UnitQuery.controllerOf(u).equals(player)).toList();
    }

    public List<Unit> unitsOf(PlayerId player, PlanetId planet) {
        return unitsOn(planet).stream().filter(u -> UnitQuery.controllerOf(u).equals(player)).toList();
    }

    /** Units {@code player} keeps on a Leadership card: they may join any Mobilize of his. */
    public List<Unit> heldOnLeadershipCards(PlayerId player) {
        return state().units().values().stream()
                .filter(u -> u.location() instanceof UnitLocation.HeldOnLeadershipCard && UnitQuery.controllerOf(u).equals(player)).toList();
    }

    public List<Unit> enemyUnitsIn(PlanetId planet, int areaIndex) {
        return unitsIn(planet, areaIndex).stream().filter(u -> !friendly(UnitQuery.controllerOf(u))).toList();
    }

    public List<Unit> enemyUnitsOn(PlanetId planet) {
        return unitsOn(planet).stream().filter(u -> !friendly(UnitQuery.controllerOf(u))).toList();
    }

    public int areaIndexOf(Unit unit) {
        return ((UnitLocation.InArea) unit.location()).areaIndex();
    }

    public UnitDef def(UnitId unit) {
        return UnitDefQuery.of(catalog, broodWar(), unit.type());
    }

    public UnitDef def(engine.catalog.UnitDefId type) {
        return UnitDefQuery.of(catalog, broodWar(), type);
    }

    /**
     * {@code RuleId.UNIT_BG_040}/{@code RuleId.BLG_BG_070}: whether {@code player} may build units
     * of {@code type} at all — a building he has constructed unlocks it, or a technology in his play
     * area does — through the engine's own unlock query.
     */
    public boolean canBuildUnitType(PlayerId player, engine.catalog.UnitDefId type) {
        return ConstructionQuery.unitTypeUnlocked(state(), catalog, player, type);
    }

    /**
     * {@code RuleId.BTL_BG_310}: which of {@code units}, retreating together to {@code areaIndex}
     * of {@code planet} in the order listed, arrive there rather than being destroyed — exactly the
     * engine's own admission rule for a {@code Command.Retreat}: a unit the area's restriction
     * forbids ({@code RuleId.UNIT_BW_015}) never fits, and the rest fill the area's printed unit
     * limit less what already stands there ({@link ConstructionQuery#effectiveUnitCountInArea},
     * Assist modules included) in order.
     */
    public List<UnitId> retreatSurvivors(PlanetId planet, int areaIndex, List<UnitId> units) {
        AreaDef dest = area(planet, areaIndex);
        int capacity = Math.max(0, dest.unitLimit()
                - ConstructionQuery.effectiveUnitCountInArea(state(), catalog, me(), planet, areaIndex));
        List<UnitId> out = new ArrayList<>();
        for (UnitId unit : units) {
            if (out.size() < capacity && AreaRestrictionQuery.permitsUnit(dest, def(unit).type())) {
                out.add(unit);
            }
        }
        return out;
    }

    /** A proxy for a unit's fighting worth: its printed cost plus one. */
    public double strength(UnitDef def) {
        return 1.0 + def.cost().mineral() + def.cost().gas();
    }

    public double strength(UnitId unit) {
        return strength(def(unit));
    }

    /** {@code RuleId.GVF_BG_020}: can {@code attacker} target a unit of {@code target}'s type? */
    public boolean canTarget(UnitDef attacker, UnitDef target) {
        return switch (target.type()) {
            case GROUND -> attacker.canTargetGround();
            case FLYING -> attacker.canTargetFlying();
        };
    }

    public Optional<Base> baseIn(PlanetId planet, int areaIndex) {
        return state().bases().values().stream()
                .filter(b -> b.planet().equals(planet) && b.areaIndex() == areaIndex)
                .findFirst();
    }

    public Optional<Base> baseOf(PlayerId player, PlanetId planet) {
        return state().bases().values().stream()
                .filter(b -> b.id().owner().equals(player) && b.planet().equals(planet))
                .findFirst();
    }

    public List<Base> basesOf(PlayerId player) {
        return state().bases().values().stream()
                .filter(b -> b.id().owner().equals(player))
                .sorted(java.util.Comparator.comparingInt(b -> b.id().index()))
                .toList();
    }

    public boolean hasEnemyBaseOn(PlanetId planet) {
        return state().bases().values().stream()
                .anyMatch(b -> !friendly(b.id().owner()) && b.planet().equals(planet));
    }

    public List<Transport> transportsOf(PlayerId player) {
        return state().transports().values().stream()
                .filter(t -> t.id().owner().equals(player))
                .sorted(java.util.Comparator.comparingInt(t -> t.id().index()))
                .toList();
    }

    public Set<PlanetId> routePlanets(RouteId route) {
        NavigationRoute r = state().routes().get(route);
        RegroupingQuery.RoutePlanets rp = RegroupingQuery.routePlanets(r);
        return Set.of(rp.a(), rp.b());
    }

    public List<NavigationRoute> routesTouching(PlanetId planet) {
        return state().routes().values().stream()
                .filter(r -> routePlanets(r.id()).contains(planet))
                .sorted(java.util.Comparator.comparingInt(r -> r.id().index()))
                .toList();
    }

    /** {@code RuleId.MOB_BG_070}: routes from {@code planet} on which {@code player} has a transport. */
    public List<RouteId> transportRoutesOf(PlayerId player, PlanetId planet) {
        return transportsOf(player).stream()
                .map(Transport::route)
                .filter(r -> routePlanets(r).contains(planet))
                .toList();
    }

    /** Four, or eight for whoever plays a second faction's pieces in Eye of the Storm ({@code SCEN-BW-340}). */
    public int ordersPerRound() {
        return 4 * ScenarioQuery.pieceSets(state(), me());
    }

    /** What {@code player} has towards the Normal Victory: his team's points together under Team Play. */
    public int conquestPoints(PlayerId player) {
        return WinQuery.conquestPointsTowardVictory(state(), player);
    }

    /** Areas of {@code planet} where {@code player} has units. */
    public Set<Integer> occupiedAreas(PlayerId player, PlanetId planet) {
        return unitsOf(player, planet).stream().map(this::areaIndexOf).collect(Collectors.toCollection(TreeSet::new));
    }
}
