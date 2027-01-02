package ai.tactician;

import ai.brain.plan.OrderPlanner;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.CommandKinds;
import ai.brain.reflex.ReflexBot;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.Engine;
import engine.ReduceResult;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.event.Event;
import engine.query.ScenarioQuery;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;

/**
 * Information-set Monte Carlo tree search for Combat-card placement (docs/architecture.md §5.4,
 * "Inside a battle, go one level deeper"; Cowling, Powley, Whitehouse 2012). Nodes are our
 * information sets — the sequence of our own placement commands since this decision, which is all
 * we observe of the placement step — and each iteration samples a determinization, descends with
 * UCT over the actions legal in that sample (availability-counted), expands one untried action,
 * plays the battle out with reflex bots to the order's resolution and backs the evaluator's score
 * up the path. Opponents' placements come from their reflex policy on the sampled state. The root
 * action with the most visits is chosen; the visit distribution is the mixed strategy.
 */
public final class CardPlacementIsmcts {

    private static final class Node {
        int visits;
        double total;
        final Map<String, Node> children = new HashMap<>();
        final Map<String, Integer> availability = new HashMap<>();
        final Map<String, Command> actions = new HashMap<>();
    }

    private final Engine engine;
    private final Catalog catalog;
    private final Rollout rollout;
    private final PlayerId seat;
    private final PolicyProfile profile;
    private final OrderPlanner planner;
    private final ReflexBot self;
    private final int stepCap;

    public CardPlacementIsmcts(Engine engine, Catalog catalog, Rollout rollout, PlayerId seat, PolicyProfile profile,
                               long gameSeed, OrderPlanner planner, int stepCap) {
        this.engine = engine;
        this.catalog = catalog;
        this.rollout = rollout;
        this.seat = seat;
        this.profile = profile;
        this.planner = planner;
        this.self = new ReflexBot(seat, catalog, profile, gameSeed, planner);
        this.stepCap = stepCap;
    }

    public Decision choose(SeatInput input, SeatMemory memory, Frame.BattleFrame battle, int iterations, long seed) {
        Node root = new Node();
        SplittableRandom rnd = new SplittableRandom(seed);
        Rollout.Horizon horizon = Rollout.Horizon.orderResolved(battle.order());
        for (int i = 0; i < iterations; i++) {
            GameState state = Determinizer.sample(input.view(), catalog, memory, seed + 7919L * i);
            Map<PlayerId, Bot> bots = new HashMap<>();
            Map<PlayerId, SeatMemory> memories = new HashMap<>();
            for (PlayerId p : state.players().keySet()) {
                bots.put(p, p.equals(seat) ? self : new ReflexBot(p, catalog, PolicyProfile.DEFAULT, seed + i, planner));
                memories.put(p, p.equals(seat) ? memory : SeatMemory.fresh(p));
            }
            List<Node> path = new ArrayList<>();
            path.add(root);
            Node node = root;
            boolean expanded = false;
            int steps = 0;
            double score = Double.NaN;
            try {
                while (steps < stepCap) {
                    if (horizon.reached(state, List.of()) || isOver(state)) {
                        score = rollout.scoreOf(state, seat);
                        break;
                    }
                    PlayerId actor = null;
                    List<Command> legal = List.of();
                    for (PlayerId p : ScenarioQuery.withUnplayedOvermind(state, state.flow().turnOrder())) {
                        legal = CommandKinds.choices(engine.legalCommands(state, p));
                        if (!CommandKinds.waits(legal)) {
                            actor = p;
                            break;
                        }
                    }
                    if (actor == null) {
                        break;
                    }
                    Command command;
                    boolean ourPlacement = actor.equals(seat) && !expanded
                            && DecisionRouter.classify(engine.viewFor(state, seat), legal).cluster() == Cluster.BATTLE_CARD_PLACEMENT;
                    if (ourPlacement) {
                        List<Command> untried = new ArrayList<>();
                        for (Command c : legal) {
                            String key = c.toString();
                            node.availability.merge(key, 1, Integer::sum);
                            node.actions.putIfAbsent(key, c);
                            if (!node.children.containsKey(key)) {
                                untried.add(c);
                            }
                        }
                        if (!untried.isEmpty()) {
                            command = untried.get(rnd.nextInt(untried.size()));
                            Node child = new Node();
                            node.children.put(command.toString(), child);
                            path.add(child);
                            node = child;
                            expanded = true;
                        } else {
                            command = uct(node, legal);
                            node = node.children.get(command.toString());
                            path.add(node);
                        }
                    } else if (expanded || !actor.equals(seat)) {
                        // Rollout phase for us after expansion, and opponents always: the reflex policy.
                        SeatInput in = new SeatInput(engine.viewFor(state, actor), legal, 2_000_000L + steps);
                        command = bots.get(actor).decide(in, memories.get(actor)).command();
                    } else {
                        SeatInput in = new SeatInput(engine.viewFor(state, actor), legal, 2_000_000L + steps);
                        command = self.decide(in, memories.get(actor)).command();
                    }
                    ReduceResult result = engine.reduce(state, command);
                    if (!(result instanceof ReduceResult.Reduced)) {
                        command = legal.get(0);
                        result = engine.reduce(state, command);
                        if (!(result instanceof ReduceResult.Reduced)) {
                            break;
                        }
                    }
                    ReduceResult.Reduced reduced = (ReduceResult.Reduced) result;
                    memories.put(actor, memories.get(actor).afterCommand(command));
                    for (Event e : reduced.events()) {
                        for (Map.Entry<PlayerId, SeatMemory> m : memories.entrySet()) {
                            m.setValue(m.getValue().afterEvent(EventRedactor.redact(e, m.getKey())));
                        }
                    }
                    state = reduced.state();
                    steps++;
                    if (horizon.reached(state, reduced.events())) {
                        score = rollout.scoreOf(state, seat);
                        break;
                    }
                }
            } catch (RuntimeException e) {
                score = Double.NaN;
            }
            if (Double.isNaN(score)) {
                continue;
            }
            for (Node n : path) {
                n.visits++;
                n.total += score;
            }
        }
        String bestKey = null;
        int bestVisits = -1;
        List<Candidate> ranked = new ArrayList<>();
        java.util.Set<String> offered = new java.util.HashSet<>();
        for (Command c : input.legal()) {
            offered.add(c.toString());
        }
        for (Map.Entry<String, Node> e : root.children.entrySet()) {
            if (!offered.contains(e.getKey())) {
                continue; // never answer with an action the real state does not offer
            }
            Node child = e.getValue();
            ranked.add(new Candidate(root.actions.get(e.getKey()), child.visits == 0 ? Double.NaN : child.total / child.visits));
            if (child.visits > bestVisits) {
                bestVisits = child.visits;
                bestKey = e.getKey();
            }
        }
        if (bestKey == null) {
            return self.decide(input, memory);
        }
        return new Decision(root.actions.get(bestKey), Cluster.BATTLE_CARD_PLACEMENT, "tactician.ismcts", ranked, Optional.empty());
    }

    /** UCT over the children legal in this determinization, with availability counts (ISMCTS). */
    private static Command uct(Node node, List<Command> legal) {
        Command best = null;
        double bestValue = Double.NEGATIVE_INFINITY;
        for (Command c : legal) {
            Node child = node.children.get(c.toString());
            if (child == null) {
                continue;
            }
            int available = node.availability.getOrDefault(c.toString(), 1);
            double mean = child.visits == 0 ? 0 : child.total / child.visits;
            double value = mean + 20.0 * Math.sqrt(Math.log(available + 1) / (child.visits + 1));
            if (value > bestValue) {
                bestValue = value;
                best = c;
            }
        }
        return best == null ? legal.get(0) : best;
    }

    private static boolean isOver(GameState state) {
        return !state.flow().stack().isEmpty() && state.flow().stack().get(0) instanceof Frame.GameOverFrame;
    }
}
