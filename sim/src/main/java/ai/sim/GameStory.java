package ai.sim;

import ai.api.RoundPlan;
import ai.brain.board.Board;
import ai.brain.board.BoardText;
import ai.brain.reflex.CommandKinds;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.strategist.seat.PlanSeat;
import engine.Engine;
import engine.EngineImpl;
import engine.ReduceResult;
import engine.catalog.Catalog;
import engine.catalog.CatalogFixtures;
import engine.command.Command;
import engine.event.Event;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.state.PlanetId;
import engine.state.UnitLocation;
import engine.state.Variant;
import engine.view.EventRedactor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.pcollections.TreePVector;

/**
 * One whole game written down to be read by a person: the board each round, each seat's plan and
 * what every order did. {@code story [seed] [a] [b] [--bg or --bw] [players] [optional rules...]} prints it; the {@link Turn}s are what
 * the tests check for orders that did nothing.
 */
public final class GameStory {

    /** One executed order. {@code did} is empty when it changed nothing on the board. */
    public record Turn(int round, PlayerId seat, String order, PlanetId planet, List<String> did, boolean traded, boolean obstructed) {
    }

    public record Story(List<String> lines, List<Turn> turns, Map<PlayerId, Bot> bots, int rejections, boolean finished) {
    }

    private GameStory() {
    }

    public static void main(String[] args) {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 1;
        String a = args.length > 1 ? args[1] : "ai";
        String b = args.length > 2 ? args[2] : a;
        boolean broodWar = args.length < 4 || !args[3].equals("--bg");
        int players = args.length > 4 ? Integer.parseInt(args[4]) : 2;
        Variant[] options = Arrays.stream(args).skip(5).map(Variant::valueOf).toArray(Variant[]::new);
        play(Arena.Config.of(players, seed, broodWar).with(options), List.of(ArenaMain.factory(a), ArenaMain.factory(b))).lines().forEach(System.out::println);
    }

    public static Story play(Arena.Config config, List<Arena.BotFactory> factories) {
        Catalog catalog = CatalogFixtures.m1Stub();
        Engine engine = new EngineImpl(catalog);
        GameState state = GameState.newGame(TreePVector.from(config.seats()), config.ruleset(), config.seed());
        Map<PlayerId, Bot> bots = new LinkedHashMap<>();
        Map<PlayerId, SeatMemory> memories = new HashMap<>();
        for (int i = 0; i < config.actors().size(); i++) {
            PlayerId p = config.actors().get(i);
            bots.put(p, factories.get(i % factories.size()).create(p, catalog, config.seed()));
            memories.put(p, SeatMemory.fresh(p));
        }
        List<String> lines = new ArrayList<>();
        List<Turn> turns = new ArrayList<>();
        Map<PlayerId, Integer> plansShown = new HashMap<>();
        int round = 0;
        int rejections = 0;
        Event.OrderRevealed current = null;
        List<String> did = new ArrayList<>();
        for (int step = 0; step < config.stepCap(); step++) {
            if (state.flow().stack().get(0) instanceof Frame.GameOverFrame over) {
                lines.add("END " + over.resolution().kind() + " winners=" + over.winners().stream().map(PlayerId::leader).toList());
                return new Story(lines, turns, bots, rejections, true);
            }
            PlayerId seat = null;
            List<Command> legal = List.of();
            for (PlayerId p : config.actors()) {
                legal = CommandKinds.choices(engine.legalCommands(state, p));
                if (!CommandKinds.waits(legal)) {
                    seat = p;
                    break;
                }
            }
            if (seat == null) {
                break;
            }
            Decision decision = bots.get(seat).decide(new SeatInput(engine.viewFor(state, seat), legal, step), memories.get(seat));
            if (bots.get(seat) instanceof PlanSeat ps && ps.history().size() > plansShown.getOrDefault(seat, 0)) {
                PlanSeat.Chosen chosen = ps.history().get(ps.history().size() - 1);
                plansShown.put(seat, ps.history().size());
                describe(lines, seat, chosen);
            }
            Command command = decision.command();
            ReduceResult result = engine.reduce(state, command);
            if (result instanceof ReduceResult.Refused refused) {
                rejections++;
                lines.add("  REFUSED " + seat.leader() + " " + command + ": " + refused.rejection());
                command = legal.get(0);
                result = engine.reduce(state, command);
                memories.put(seat, memories.get(seat).afterCommand(command));
            } else {
                memories.put(seat, memories.get(seat).afterDecision(decision));
            }
            GameState before = state;
            state = ((ReduceResult.Reduced) result).state();
            boolean traded = command instanceof Command.TakeEventCardOption;
            for (Event e : ((ReduceResult.Reduced) result).events()) {
                memories.replaceAll((p, m) -> m.afterEvent(EventRedactor.redact(e, p)));
                switch (e) {
                    case Event.PlanningPhaseBegan x -> {
                        round++;
                        lines.add("=== round " + round);
                        lines.add(BoardText.render(new Board(engine.viewFor(state, config.seats().get(0)), catalog)));
                    }
                    case Event.OrderRevealed x -> {
                        current = x;
                        did.clear();
                    }
                    case Event.OrderReturned x -> {
                        if (current != null) {
                            Turn turn = new Turn(round, current.order().owner(), current.order().type().name(), current.planet(),
                                    List.copyOf(did), traded, false);
                            turns.add(turn);
                            lines.add("  " + turn.seat().leader() + " " + turn.order() + "@" + turn.planet().name() + ": "
                                    + (turn.traded() ? "TRADED FOR AN EVENT CARD" : did.isEmpty() ? "NOTHING" : String.join(", ", did)));
                            current = null;
                        }
                    }
                    default -> effect(e, before).ifPresent(did::add);
                }
            }
        }
        return new Story(lines, turns, bots, rejections, false);
    }

    private static void describe(List<String> lines, PlayerId seat, PlanSeat.Chosen chosen) {
        lines.add("  " + (chosen.kind() == ai.api.CallKind.DEEP ? "plan " : "rethink ") + seat.leader() + " [" + chosen.source() + (chosen.why().isEmpty() ? "" : " (" + chosen.why() + ")") + ", " + chosen.waited().toMillis() + " ms] " + chosen.plan().goal());
        for (RoundPlan.Order o : chosen.plan().orders()) {
            lines.add("     " + o.type() + "@" + o.planet() + " " + o.purpose() + " "
                    + o.moves().stream().map(m -> m.count() + " " + m.unit() + " " + m.from() + "/" + m.fromArea() + ">" + m.toArea()).toList()
                    + o.buys().stream().map(b -> b.count() + " " + b.item() + (b.area() >= 0 ? "/" + b.area() : "")
                    + (b.toPlanet().isEmpty() ? "" : ">" + b.toPlanet())).toList());
        }
        chosen.problems().forEach(p -> lines.add("     PROBLEM " + p));
        if (chosen.drafts().isEmpty()) {
            return;
        }
        lines.add("     drafts: " + chosen.drafts().stream().map(d -> String.format(Locale.ROOT, "%s %.1f%s", d.plan().goal(), d.score(),
                d.problems().isEmpty() ? "" : " " + d.problems())).toList());
    }

    private static java.util.Optional<String> effect(Event e, GameState before) {
        return java.util.Optional.ofNullable(switch (e) {
            case Event.UnitBuilt x -> "+" + x.unit().type().key();
            case Event.WorkersBuilt x -> "+worker";
            case Event.TransportBuilt x -> "+transport";
            case Event.BaseBuilt x -> "+BASE";
            case Event.BuildingPurchased x -> "+building";
            case Event.ModulePurchased x -> "+module";
            case Event.ResearchStepAdvanced x -> "cards";
            case Event.TechnologyPurchased x -> "+technology";
            case Event.UnitMoved x -> {
                String from = before.units().get(x.unit()) != null && before.units().get(x.unit()).location() instanceof UnitLocation.InArea in
                        ? in.planet().name() + "/" + in.areaIndex() : "?";
                yield x.unit().type().key() + " " + from + ">" + x.planet().name() + "/" + x.areaIndex();
            }
            case Event.ScenarioItemPlaced x -> x.item() + " " + x.place();
            case Event.BaseDestroyed x -> "BASE OF " + x.player().leader() + " DESTROYED";
            case Event.OrderTokenPlacedInBattle x -> "BATTLE";
            case Event.UnitDestroyed x -> x.player().leader() + " loses " + x.unit().type().key();
            case Event.BattleOutcomeDetermined x -> x.outcome().toString();
            default -> null;
        });
    }
}
