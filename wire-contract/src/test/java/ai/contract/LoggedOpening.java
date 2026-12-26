package ai.contract;

import ai.brain.router.Cluster;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.CatalogFixtures;
import engine.catalog.ResourceType;
import engine.catalog.Side;
import engine.command.Command;
import engine.state.LeadershipCardId;
import engine.state.LeadershipCardResolution;
import engine.state.OrderType;
import engine.state.PlayerId;
import engine.state.RouteId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * The opening of the live game of 2026-12-26 in which the AI wasted two of its four orders, as both
 * sides played it: Raynor (player1) on Antiga Prime next to Halcyon, Aldaris (player2) on Moria
 * next to Hydrax, his transport on the z-axis route between the two. A seat follows its script and
 * leaves everything else to {@code rest}.
 */
final class LoggedOpening implements Bot {

    /** Deals these planets to these seats and lets player1 go first. */
    static final long SEED = 40147;

    /** One command of the log, picked from what the server offers. */
    private interface Step {
        Optional<Command> in(List<Command> legal);
    }

    private final Bot rest;
    private final Deque<Step> script;

    private LoggedOpening(Bot rest, List<Step> script) {
        this.rest = rest;
        this.script = new ArrayDeque<>(script);
    }

    /** The person's seat: setup and the whole first round. */
    static LoggedOpening person(Bot rest) {
        return new LoggedOpening(rest, List.of(
                offered(c -> c instanceof Command.ChooseFaction f && f.faction().name().equals("RAYNOR")),
                legal -> storageFacilities(),
                offered(c -> c instanceof Command.PlacePlanet p && p.planet().name().equals("halcyon")),
                offered(c -> c instanceof Command.DeclineBasePlacement),
                offered(c -> attached(c, "antiga_prime", "halcyon", Side.SOUTH, Side.NORTH)),
                offered(c -> c instanceof Command.PlaceBase b && b.areaIndex() == 1),
                offered(c -> zAxis(c, "antiga_prime", Side.WEST, "hydrax", Side.EAST)),
                offered(c -> c instanceof Command.PlaceStartingForces f && f.transportRoute().equals(new RouteId(2))),
                offered(c -> order(c, OrderType.BUILD, "halcyon")),
                offered(c -> order(c, OrderType.MOBILIZE, "halcyon")),
                offered(c -> order(c, OrderType.RESEARCH, "antiga_prime")),
                offered(c -> order(c, OrderType.BUILD, "antiga_prime")),
                offered(c -> reveal(c, "antiga_prime")),
                offered(c -> reveal(c, "antiga_prime")),
                offered(c -> reveal(c, "halcyon")),
                offered(c -> c instanceof Command.ExecuteOrder),
                offered(c -> c instanceof Command.TransportUnit t && t.unit().type().key().equals("terran_vulture") && t.destAreaIndex() == 0),
                offered(c -> c instanceof Command.TransportUnit t && t.unit().type().key().equals("terran_marine") && t.destAreaIndex() == 2),
                offered(c -> c instanceof Command.TransportUnit t && t.unit().type().key().equals("terran_marine") && t.destAreaIndex() == 1),
                offered(c -> c instanceof Command.PassMobilizeStep),
                offered(c -> reveal(c, "halcyon")),
                offered(c -> c instanceof Command.ExecuteOrder),
                offered(c -> c instanceof Command.BuildBase b && b.areaIndex() == 0)));
    }

    /** The AI's seat: setup only, so that its rounds are its own. */
    static LoggedOpening ai(Bot rest) {
        return new LoggedOpening(rest, List.of(
                offered(c -> c instanceof Command.ChooseFaction f && f.faction().name().equals("ALDARIS")),
                offered(c -> c instanceof Command.ChooseLeadershipCard l && named(l, "Predestined")),
                offered(c -> attached(c, "moria", "halcyon", Side.NORTH, Side.EAST)),
                offered(c -> c instanceof Command.PlaceBase b && b.areaIndex() == 0),
                offered(c -> attached(c, "hydrax", "moria", Side.WEST, Side.NORTH)),
                offered(c -> zAxis(c, "hydrax", Side.WEST, "moria", Side.NORTH)),
                offered(c -> c instanceof Command.PlaceStartingForces f && f.transportRoute().equals(new RouteId(4)))));
    }

    int left() {
        return script.size();
    }

    @Override
    public PlayerId seat() {
        return rest.seat();
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        Cluster cluster = DecisionRouter.classify(input.view(), input.legal()).cluster();
        if (!script.isEmpty()) {
            Optional<Command> next = script.peek().in(input.legal());
            if (next.isPresent()) {
                script.poll();
                return Decision.of(next.get(), cluster, "log");
            }
        }
        return rest.decide(input, memory);
    }

    @Override
    public void prepare(SeatInput input, SeatMemory memory) {
        rest.prepare(input, memory);
    }

    private static Step offered(Predicate<Command> meant) {
        return legal -> legal.stream().filter(meant).findFirst();
    }

    /** The engine accepts this card with a choice of tokens but doesn't list it among the legal commands. */
    private static Optional<Command> storageFacilities() {
        LeadershipCardId card = CatalogFixtures.m1Stub().leadershipCards().entrySet().stream()
                .filter(e -> e.getValue().printedName().equals("Storage Facilities")).findFirst().orElseThrow().getKey();
        return Optional.of(new Command.ChooseLeadershipCard(new PlayerId("player1"), card,
                Optional.of(new LeadershipCardResolution.GrantsResourceTokensChoice(Map.of(ResourceType.MINERAL, 3)))));
    }

    private static boolean attached(Command c, String planet, String to, Side at, Side with) {
        return c instanceof Command.PlacePlanet p && p.planet().name().equals(planet)
                && p.attachment().filter(a -> a.existingPlanet().name().equals(to) && a.existingPlanetPrintedSide() == at
                        && a.newPlanetPrintedSide() == with).isPresent();
    }

    private static boolean zAxis(Command c, String major, Side majorSide, String minor, Side minorSide) {
        return c instanceof Command.PlaceZAxisRoute z
                && z.majorEnd().planet().name().equals(major) && z.majorEnd().side() == majorSide
                && z.minorEnd().planet().name().equals(minor) && z.minorEnd().side() == minorSide;
    }

    private static boolean named(Command.ChooseLeadershipCard c, String name) {
        return CatalogFixtures.m1Stub().leadershipCards().get(c.card()).printedName().equals(name);
    }

    private static boolean order(Command c, OrderType type, String planet) {
        return c instanceof Command.PlaceOrder o && o.type() == type && o.planet().name().equals(planet) && !o.special();
    }

    private static boolean reveal(Command c, String planet) {
        return c instanceof Command.RevealOrder r && r.planet().name().equals(planet);
    }
}
