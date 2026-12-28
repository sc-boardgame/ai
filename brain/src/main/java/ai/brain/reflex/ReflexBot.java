package ai.brain.reflex;

import ai.brain.board.Board;
import ai.brain.plan.HeuristicOrderPlanner;
import ai.brain.plan.OrderPlanner;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.policies.BattlePolicy;
import ai.brain.reflex.policies.BuildPolicy;
import ai.brain.reflex.policies.CardOfferPolicy;
import ai.brain.reflex.policies.DefaultPolicy;
import ai.brain.reflex.policies.ExecutionPolicy;
import ai.brain.reflex.policies.MobilizePolicy;
import ai.brain.reflex.policies.PlanningPolicy;
import ai.brain.reflex.policies.RegroupingPolicy;
import ai.brain.reflex.policies.ResearchPolicy;
import ai.brain.reflex.policies.SetupPolicy;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionContext;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The rule-based player (docs/architecture.md §3.1 "Foundation layer", milestone A1): routes every
 * decision to a cluster and runs that cluster's provider chain, ending in {@link DefaultPolicy}, so
 * it always answers with one of the offered commands. Deterministic given the game seed.
 */
public final class ReflexBot implements Bot {

    private final PlayerId seat;
    private final Catalog catalog;
    private volatile PolicyProfile profile;
    private int switchedInRound = -1;
    private final long gameSeed;
    private final Map<Cluster, List<Policy>> chains;
    private final Policy fallback = new DefaultPolicy();

    public ReflexBot(PlayerId seat, Catalog catalog, PolicyProfile profile, long gameSeed) {
        this(seat, catalog, profile, gameSeed, new HeuristicOrderPlanner());
    }

    public ReflexBot(PlayerId seat, Catalog catalog, PolicyProfile profile, long gameSeed, OrderPlanner planner) {
        this(seat, catalog, profile, gameSeed, planner, MobilizePolicy.Stance.DEFAULT);
    }

    /** A reflex bot whose Move Units step follows {@code stance} — the tactician's rollout player. */
    public ReflexBot(PlayerId seat, Catalog catalog, PolicyProfile profile, long gameSeed, OrderPlanner planner,
                     MobilizePolicy.Stance stance) {
        this.seat = seat;
        this.catalog = catalog;
        this.profile = profile;
        this.gameSeed = gameSeed;
        Policy setup = new SetupPolicy();
        Policy planning = new PlanningPolicy(planner);
        Policy execution = new ExecutionPolicy();
        Policy build = new BuildPolicy();
        Policy mobilize = new MobilizePolicy(stance);
        Policy research = new ResearchPolicy();
        Policy battle = new BattlePolicy();
        Policy regrouping = new RegroupingPolicy();
        Policy offers = new CardOfferPolicy();
        this.chains = Map.ofEntries(
                Map.entry(Cluster.SETUP_CHOOSE_FACTION, List.of(setup)),
                Map.entry(Cluster.SETUP_CHOOSE_LEADERSHIP, List.of(setup)),
                Map.entry(Cluster.SETUP_PLACE_PLANET, List.of(setup)),
                Map.entry(Cluster.SETUP_PLACE_BASE, List.of(setup)),
                Map.entry(Cluster.SETUP_PLACE_Z_AXIS_ROUTE, List.of(setup)),
                Map.entry(Cluster.SETUP_PLACE_STARTING_FORCES, List.of(setup)),
                Map.entry(Cluster.SETUP_PLACE_INSTALLATION, List.of(setup)),
                Map.entry(Cluster.SETUP_CHOOSE_EVENT_CARDS, List.of(regrouping)),
                Map.entry(Cluster.PLANNING_PLACE_ORDER, List.of(planning)),
                Map.entry(Cluster.PLANNING_DEFEND_ORDER, List.of(planning)),
                Map.entry(Cluster.PLANNING_CLOSE_CHOICE, List.of(planning)),
                Map.entry(Cluster.EXECUTION_REVEAL, List.of(execution)),
                Map.entry(Cluster.EXECUTION_EXECUTE_OR_EVENT, List.of(execution)),
                Map.entry(Cluster.EXECUTION_REVEAL_REACTION, List.of(offers)),
                Map.entry(Cluster.BUILD_PURCHASES, List.of(build)),
                Map.entry(Cluster.MOBILIZE_MOVE_UNITS, List.of(mobilize)),
                Map.entry(Cluster.DEFEND_MOVE_UNITS, List.of(mobilize)),
                Map.entry(Cluster.RESEARCH, List.of(research)),
                Map.entry(Cluster.BATTLE_START_ABILITIES, List.of(battle)),
                Map.entry(Cluster.BATTLE_ARRANGEMENT, List.of(battle)),
                Map.entry(Cluster.BATTLE_SUPPORT, List.of(battle)),
                Map.entry(Cluster.BATTLE_CARD_PLACEMENT, List.of(battle)),
                Map.entry(Cluster.BATTLE_RESOLVE, List.of(battle)),
                Map.entry(Cluster.BATTLE_PENDING_CHOICE, List.of(battle)),
                Map.entry(Cluster.BATTLE_RETREAT, List.of(battle)),
                Map.entry(Cluster.REGROUPING_LEADERSHIP, List.of(setup)),
                Map.entry(Cluster.REGROUPING_PLAY_EVENT_CARD, List.of(regrouping)),
                Map.entry(Cluster.REGROUPING_STRATEGY_CHOICE, List.of(regrouping)),
                Map.entry(Cluster.REGROUPING_LEADERSHIP_EFFECT, List.of(regrouping)),
                Map.entry(Cluster.REGROUPING_CHOICE, List.of(regrouping, offers)),
                Map.entry(Cluster.HERO_RETALIATION, List.of(offers)),
                Map.entry(Cluster.DISCARD_TO_HAND_LIMIT, List.of(regrouping)));
    }

    @Override
    public PlayerId seat() {
        return seat;
    }

    /** At the round's first placement, applies the doctrine's exit condition; returns a journal tag or null. */
    private String maybeSwitchDoctrine(DecisionContext context, Board board, SeatMemory memory) {
        if (context.cluster() != Cluster.PLANNING_PLACE_ORDER || !memory.ownOrders().isEmpty()
                || switchedInRound == memory.round()) {
            return null;
        }
        switchedInRound = memory.round();
        Optional<ai.brain.profile.Doctrine> next = ai.brain.profile.DoctrineSwitching.exit(board, memory.round(), profile.doctrine());
        if (next.isEmpty()) {
            return null;
        }
        profile = profile.withDoctrine(next.get());
        return "{doctrine->" + next.get() + "}";
    }

    /** The profile in force — the doctrine may have switched mid-game (docs/architecture.md §5.8). */
    public PolicyProfile profile() {
        return profile;
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        if (input.legal().isEmpty()) {
            throw new IllegalArgumentException("decide called with no legal commands");
        }
        DecisionContext context = DecisionRouter.classify(input.view(), input.legal());
        if (context.cluster() == Cluster.SINGLE_CANDIDATE) {
            return Decision.of(input.legal().get(0), Cluster.SINGLE_CANDIDATE, "reflex.single");
        }
        DecisionRng rng = DecisionRng.of(gameSeed, seat, input.seq());
        Board board = new Board(input.view(), catalog);
        String switched = maybeSwitchDoctrine(context, board, memory);
        Situation situation = new Situation(context, input, memory, board, profile, rng);
        for (Policy policy : chains.getOrDefault(context.cluster(), List.of())) {
            Optional<Decision> decision = policy.decide(situation);
            if (decision.isPresent()) {
                Decision d = decision.get();
                return switched == null ? d
                        : new Decision(d.command(), d.cluster(), d.provider() + switched, d.candidates(), d.playInstance());
            }
        }
        return fallback.decide(situation).orElseThrow();
    }
}
