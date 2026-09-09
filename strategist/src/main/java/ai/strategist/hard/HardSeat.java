package ai.strategist.hard;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Contingency;
import ai.api.Directive;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.brain.board.Board;
import ai.brain.plan.OrderPlanner;
import ai.brain.profile.PolicyProfile;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionContext;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlanAwareOrderPlanner;
import ai.strategist.client.StrategistClient;
import ai.strategist.context.ReportBuilder;
import ai.strategist.plan.Contingencies;
import ai.strategist.plan.Facts;
import ai.strategist.plan.PlanCache;
import ai.strategist.plan.ThinkingClock;
import engine.catalog.Catalog;
import engine.state.Frame;
import engine.state.PlayerId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The Hard tier's seat (docs/architecture.md §5.8 "Hard", §5.10, §5.11): wraps a reflex or
 * tactical bot whose Planning placements go through a {@link PlanAwareOrderPlanner}, keeps the
 * seat's {@link PlanCache}, posts background situation reports at the start of each round
 * (draft, then deep), and on every strategic decision computes the {@link SurpriseScore} against
 * the current plan: mode 0 acts, mode 1 acts locally, modes 2 and 3 post an urgent report and
 * long-poll the draft or deep plan up to the mode's deadline and the {@link ThinkingClock}'s
 * remainder. Contingencies that fire become directives for the planner. Every plan version used
 * and every deviation is kept for the journal and the next report. Once a round with a plan is
 * over — at the seat's first decision of the Regrouping phase, or failing one, right before the
 * next round's plans are asked for — it posts a background {@code reflection} report summarising
 * what the round did to the plan; the answer's notes are the memo every later report carries
 * ({@link SituationReport#memo()}), so the strategist reads its own hindsight next round. Nothing
 * here talks to the engine beyond the redacted view; nothing in the plan is ever sent to the server.
 */
public final class HardSeat implements Bot {

    /** What happened around one strategic decision, for the journal and tests. */
    public record Wait(long seq, Cluster cluster, double score, WaitMode mode, List<SurpriseScore.Contribution> contributions,
                       Duration waited, Optional<Integer> planVersion, List<Directive> directives, String outcome) {
    }

    private final PlayerId seat;
    private final Catalog catalog;
    private final PolicyProfile profile;
    private final StrategistClient client;
    private final String gameId;
    private final ThinkingClock clock;
    private final ReportBuilder reports;
    private final PlanCache cache = new PlanCache();
    private final Bot inner;
    private final List<SituationReport.Deviation> deviations = new ArrayList<>();
    private final List<Wait> waits = new ArrayList<>();
    private Optional<PlanAwareOrderPlanner.Advice> advice = Optional.empty();
    private Optional<Snapshot> previous = Optional.empty();
    private Optional<Snapshot> roundStart = Optional.empty();
    private int plannedRound = -1;
    private int reflectedRound = -1;
    private int waitsAtRoundStart;
    private Optional<Long> pendingReflection = Optional.empty();
    private final Set<Long> reflectionsTaken = new HashSet<>();
    private String memo = "";
    private long budgetUsed;

    /**
     * @param innerFactory builds the fast layers around the plan-aware order planner — a
     *                     {@code ReflexBot} or a {@code TacticalBot}
     */
    public HardSeat(PlayerId seat, Catalog catalog, PolicyProfile profile, StrategistClient client, String gameId,
                    ThinkingClock clock, Function<OrderPlanner, Bot> innerFactory) {
        this.seat = seat;
        this.catalog = catalog;
        this.profile = profile;
        this.client = client;
        this.gameId = gameId;
        this.clock = clock;
        this.reports = new ReportBuilder(catalog);
        this.inner = innerFactory.apply(new PlanAwareOrderPlanner(s -> advice, deviations::addAll));
    }

    @Override
    public PlayerId seat() {
        return seat;
    }

    public PlanCache cache() {
        return cache;
    }

    public List<Wait> waits() {
        return List.copyOf(waits);
    }

    public Optional<Wait> lastWait() {
        return waits.isEmpty() ? Optional.empty() : Optional.of(waits.get(waits.size() - 1));
    }

    /** The strategist's reflection on the last completed round, as every report now carries it; empty until one arrived. */
    public String memo() {
        return memo;
    }

    /** How many reflection memos have arrived this game. */
    public int reflections() {
        return reflectionsTaken.size();
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        Board board = new Board(input.view(), catalog);
        DecisionContext context = DecisionRouter.classify(input.view(), input.legal());
        Snapshot now = Snapshot.of(board, memory, catalog, input.seq());
        Facts facts = FactsBuilder.facts(now, previous, memory);
        Assumptions assumptions = new Assumptions(input.seq(), memory.round(), profile.doctrine().name(),
                ReportBuilder.planetsHash(board), ReportBuilder.ownFaceDown(memory));
        List<Assumptions.Placement> revealedByUs = ReportBuilder.revealedByUs(memory);

        pullReflection();
        if (context.frame(Frame.RegroupingFrame.class).isPresent() && planExistsFor(memory.round()) && reflectedRound != memory.round()) {
            // The round is decided: reflect on it while the opponents take their Regrouping steps.
            reflect(input, memory, now);
        }
        if (context.cluster() == Cluster.PLANNING_PLACE_ORDER && memory.round() != plannedRound) {
            // No decision of ours passed through Regrouping: reflect on the last round now, before
            // asking for this one's plans, so an in-process answer already reaches the draft.
            if (planExistsFor(memory.round() - 1) && reflectedRound != memory.round() - 1) {
                // The memory already counts the new round; the report is about the one before it,
                // so it is built as of that round — "Round 1 is over", assumptions for round 1 —
                // or the memo it produces would be filed under, and read back for, the wrong round.
                SeatMemory lastRound = new SeatMemory(memory.seat(), memory.round() - 1, memory.ownOrders(),
                        memory.revealed(), memory.revealedThisRound(), memory.cards(), memory.habits());
                reflect(input, lastRound, now);
            }
            // docs/architecture.md §5.10: the round's draft and deep plans, computed in the background.
            plannedRound = memory.round();
            roundStart = Optional.of(now);
            waitsAtRoundStart = waits.size();
            pullLatest();
            SituationReport draft = report(input, memory, CallKind.DRAFT, Priority.BACKGROUND, WaitMode.DRAFT.deadline().toMillis(), "");
            client.submit(draft);
            client.submit(draft.withCallKind(CallKind.DEEP).withPriority(Priority.BACKGROUND, WaitMode.DEEP.deadline().toMillis()));
            // Background answers that are already there (a recorded or in-process strategist) are picked up now.
            client.await(seat.leader(), input.seq(), CallKind.DEEP, Duration.ZERO).ifPresent(this::store);
            client.await(seat.leader(), input.seq(), CallKind.DRAFT, Duration.ZERO).ifPresent(this::store);
        }

        Optional<PlanCache.Version> current = cache.current(assumptions, revealedByUs);
        Wait wait = null;
        if (isStrategic(context.cluster())) {
            SurpriseScore.Score score = SurpriseScore.score(seat.leader(), now, previous, facts, current.map(v -> v.plan().plan()));
            WaitMode mode = WaitMode.of(score.total());
            Duration waited = Duration.ZERO;
            String outcome = "acted";
            if (mode.waits()) {
                Duration allowed = min(mode.deadline(), clock.remaining(memory.round()));
                if (allowed.isZero()) {
                    outcome = "thinking clock spent";
                } else {
                    CallKind kind = mode == WaitMode.DEEP ? CallKind.DEEP : CallKind.DRAFT;
                    SituationReport urgent = report(input, memory, kind, Priority.URGENT, allowed.toMillis(), score.delta());
                    long t0 = System.nanoTime();
                    Optional<Plan> plan = client.submit(urgent) ? client.await(seat.leader(), input.seq(), kind, allowed) : Optional.empty();
                    waited = Duration.ofNanos(System.nanoTime() - t0);
                    clock.spend(memory.round(), waited);
                    if (plan.isPresent()) {
                        store(plan.get());
                        current = cache.current(assumptions, revealedByUs);
                        outcome = "plan arrived";
                    } else {
                        outcome = "no plan in time";
                    }
                }
            }
            List<Directive> directives = new ArrayList<>();
            if (current.isPresent()) {
                for (Contingency c : Contingencies.matching(current.get().plan().plan(), facts)) {
                    directives.add(c.then());
                }
            }
            wait = new Wait(input.seq(), context.cluster(), score.total(), mode, score.contributions(), waited,
                    current.map(PlanCache.Version::version), directives, outcome);
            waits.add(wait);
            advice = current.map(v -> new PlanAwareOrderPlanner.Advice(v.plan().plan(), directives, v.version()));
        } else {
            advice = Optional.empty();
        }

        Decision decision = inner.decide(input, memory);
        if (advice.isPresent() && context.cluster() == Cluster.PLANNING_PLACE_ORDER) {
            int version = advice.get().planVersion();
            cache.markUsed(version, input.seq());
            decision = new Decision(decision.command(), decision.cluster(), decision.provider() + "+plan.v" + version,
                    decision.candidates(), decision.playInstance());
        }
        previous = Optional.of(now);
        return decision;
    }

    /** The strategic clusters: the only ones that may wait (docs/architecture.md §5.11 "Mechanical decisions never enter this table"). */
    static boolean isStrategic(Cluster cluster) {
        return switch (cluster) {
            case PLANNING_PLACE_ORDER, PLANNING_DEFEND_ORDER, REGROUPING_PLAY_EVENT_CARD, RESEARCH -> true;
            default -> false;
        };
    }

    private SituationReport report(SeatInput input, SeatMemory memory, CallKind kind, Priority priority, long deadlineMs, String delta) {
        Optional<Plan> last = cache.latest().map(PlanCache.Version::plan);
        List<SituationReport.Deviation> reported = List.copyOf(deviations);
        SituationReport r = reports.build(input, memory, profile, new ReportBuilder.Extras(gameId, kind, priority, deadlineMs, last,
                memo, reported, new SituationReport.Budget(0, budgetUsed), delta, List.of()));
        return r;
    }

    /** Whether a draft or deep plan for {@code round} has arrived — the thing a reflection looks back at. */
    private boolean planExistsFor(int round) {
        return cache.versions().stream().anyMatch(v -> v.plan().assumptions().round() == round);
    }

    /**
     * Posts the reflection report for the round in progress (docs/architecture.md §5.6.2 "Slow
     * tier", §5.10): the last plan, the deviations, and a summary of what the round did to the
     * plan since its first placement. Background priority, the reflection's own model and budget.
     */
    private void reflect(SeatInput input, SeatMemory memory, Snapshot now) {
        Facts sinceRoundStart = FactsBuilder.facts(now, roundStart, memory);
        String summary = roundSummary(memory, now, sinceRoundStart);
        SituationReport r = report(input, memory, CallKind.REFLECTION, Priority.BACKGROUND, WaitMode.DRAFT.deadline().toMillis() * 2, summary);
        reflectedRound = memory.round();
        if (client.submit(r)) {
            pendingReflection = Optional.of(input.seq());
            pullReflection(); // an in-process or recorded strategist may have answered already
        }
    }

    /** Takes the memo of a posted reflection if its answer has arrived; never waits. */
    private void pullReflection() {
        if (pendingReflection.isEmpty()) {
            return;
        }
        client.await(seat.leader(), pendingReflection.get(), CallKind.REFLECTION, Duration.ZERO).ifPresent(this::store);
    }

    /** The round in words, for the reflection report's {@code delta} (docs/architecture.md §5.11's vocabulary). */
    String roundSummary(SeatMemory memory, Snapshot now, Facts facts) {
        StringBuilder out = new StringBuilder("Round ").append(memory.round()).append(" is over. ");
        int cpNow = now.conquestPoints().getOrDefault(seat.leader(), 0);
        int cpBefore = roundStart.map(s -> s.conquestPoints().getOrDefault(seat.leader(), 0)).orElse(cpNow);
        out.append("Conquest points: ").append(cpNow).append(" (").append(cpNow - cpBefore >= 0 ? "+" : "").append(cpNow - cpBefore)
                .append(" this round; ").append(facts.cpDeltaVsLeader() > 0 ? facts.cpDeltaVsLeader() + " behind the leader"
                        : facts.cpDeltaVsLeader() < 0 ? -facts.cpDeltaVsLeader() + " ahead" : "level with the best opponent").append("). ");
        out.append("Bases lost: ").append(facts.basesLost().isEmpty() ? "none" : String.join(", ", facts.basesLost())).append(". ");
        out.append("Battles won: ").append(facts.battlesWon().isEmpty() ? "none" : String.join(", ", facts.battlesWon()))
                .append("; lost: ").append(facts.battlesLost().isEmpty() ? "none" : String.join(", ", facts.battlesLost())).append(". ");
        List<String> ours = new ArrayList<>();
        List<String> theirs = new ArrayList<>();
        for (Facts.Revealed r : facts.revealedThisRound()) {
            (r.owner().equals(seat.leader()) ? ours : theirs).add(r.type().toLowerCase() + " on " + r.planet());
        }
        out.append("Our orders revealed: ").append(ours.isEmpty() ? "none" : String.join(", ", ours)).append(". ");
        out.append("Theirs: ").append(theirs.isEmpty() ? "none" : String.join(", ", theirs)).append(". ");
        int surprises = 0;
        List<String> modes = new ArrayList<>();
        for (int i = waitsAtRoundStart; i < waits.size(); i++) {
            Wait w = waits.get(i);
            if (w.mode() != WaitMode.ACT) {
                surprises++;
                modes.add(w.mode().name().toLowerCase() + " (" + w.outcome() + ")");
            }
        }
        out.append("Surprises that made the seat stop and think: ").append(surprises)
                .append(surprises == 0 ? "" : " — " + String.join(", ", modes)).append(". ");
        out.append("Deviations from the plan still unreported: ").append(deviations.size()).append(".");
        if (facts.endDrawsNear() > 0) {
            out.append(" \"The End Draws Near\" resolved ").append(facts.endDrawsNear()).append(" of 2.");
        }
        return out.toString();
    }

    private void pullLatest() {
        client.latest(seat.leader()).ifPresent(this::store);
    }

    private void store(Plan plan) {
        if (plan.callKind() == CallKind.REFLECTION) {
            // A memo, not a plan: it never enters the cache, so it can never be "current".
            if (reflectionsTaken.add(plan.basedOnSeq())) {
                memo = plan.plan().notes();
                budgetUsed += plan.usage().total();
                if (pendingReflection.map(seq -> seq == plan.basedOnSeq()).orElse(false)) {
                    pendingReflection = Optional.empty();
                }
            }
            return;
        }
        if (cache.byKey(plan.seat(), plan.basedOnSeq(), plan.callKind()).isEmpty()) {
            cache.store(plan);
            budgetUsed += plan.usage().total();
            deviations.clear(); // the strategist has seen them in the report that produced this plan
        }
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
