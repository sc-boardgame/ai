package ai.strategist.seat;

import ai.api.CallKind;
import ai.api.Json;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.brain.board.Board;
import ai.brain.eval.Evaluator;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionContext;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.BattleLog;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlanExecutor;
import ai.strategist.client.StrategistClient;
import ai.strategist.context.ReportBuilder;
import ai.tactician.TacticalBot;
import ai.tactician.round.PlanDrafts;
import ai.tactician.round.PlanTrial;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The AI opponent: once a round it settles on a {@link RoundPlan}, then plays the round from it
 * without waiting for anything (docs/architecture.md §5). The plan comes from the strategist, who
 * is shown the best plans written by rule ({@link PlanDrafts}); it is rehearsed in the engine
 * ({@link PlanTrial}) and, if an order would not do what it is for, sent back once with what went
 * wrong. No answer in time, or one that still does not work, and the best draft is played instead.
 * {@link PlanExecutor} carries the plan out; what it leaves open — battles, cards, payments — is
 * the {@link TacticalBot}'s.
 */
public final class PlanSeat implements Bot {

    /**
     * What a round is played from and how it came about. {@code why} says why the strategist's plan
     * is not the one, and is empty when it is; {@code drafts} are the plans written by rule, best first.
     */
    public record Chosen(int round, RoundPlan plan, String source, String why, List<String> problems, Duration waited,
                         List<PlanDrafts.Tried> drafts) {
        public boolean byStrategist() {
            return why.isEmpty();
        }
    }

    private static final int SHOWN_DRAFTS = 3;
    /** With less than this left a repair would not come back in time, so it is not asked for. */
    private static final Duration REPAIR_TIME = Duration.ofSeconds(6);

    private final PlayerId seat;
    private final Catalog catalog;
    private final long gameSeed;
    private final StrategistClient client;
    private final String gameId;
    private final Duration patience;
    private final ReportBuilder reports;
    private final PlanTrial trial;
    private final TacticalBot fast;
    private final Consumer<Chosen> settled;
    private final List<Chosen> history = new ArrayList<>();
    private PlanExecutor executor;
    private int plannedRound = -1;
    private Set<String> bases = Set.of();
    private Optional<Plan> lastPlan = Optional.empty();

    /** @param patience how long settling on a round's plan may take in all: drafts, answer, rehearsal and repair */
    public PlanSeat(PlayerId seat, Catalog catalog, long gameSeed, StrategistClient client, String gameId, Duration patience) {
        this(seat, catalog, gameSeed, client, gameId, patience, c -> { });
    }

    /** @param settled told each round what it is played from */
    public PlanSeat(PlayerId seat, Catalog catalog, long gameSeed, StrategistClient client, String gameId, Duration patience,
                    Consumer<Chosen> settled) {
        this.seat = seat;
        this.catalog = catalog;
        this.gameSeed = gameSeed;
        this.client = client;
        this.gameId = gameId;
        this.patience = patience;
        this.settled = settled;
        this.reports = new ReportBuilder(catalog);
        this.trial = new PlanTrial(seat, catalog, gameSeed, new Evaluator());
        this.fast = new TacticalBot(seat, catalog, PolicyProfile.DEFAULT, gameSeed, TacticalBot.Budget.MEDIUM);
    }

    @Override
    public PlayerId seat() {
        return seat;
    }

    public List<Chosen> history() {
        return List.copyOf(history);
    }

    @Override
    public Decision decide(SeatInput input, SeatMemory memory) {
        DecisionContext context = DecisionRouter.classify(input.view(), input.legal());
        if (context.cluster() == Cluster.PLANNING_PLACE_ORDER) {
            prepare(input, memory);
        }
        if (executor == null || memory.round() != plannedRound) {
            return fast.decide(input, memory);
        }
        Situation s = new Situation(context, input, memory, new Board(input.view(), catalog), PolicyProfile.DEFAULT,
                DecisionRng.of(gameSeed, seat, input.seq()));
        return executor.decide(s).orElseGet(() -> fast.decide(executor.open(s), memory));
    }

    /** Settles on the round's plan; the seat's client calls it as the round begins, so that no seat waits for another one's plan. */
    @Override
    public void prepare(SeatInput input, SeatMemory memory) {
        if (memory.round() != plannedRound) {
            plannedRound = memory.round();
            executor = new PlanExecutor(settle(input, memory));
            settled.accept(history.get(history.size() - 1));
        }
    }

    private RoundPlan settle(SeatInput input, SeatMemory memory) {
        long start = System.nanoTime();
        List<PlanDrafts.Tried> drafts = PlanDrafts.ranked(trial, new Board(input.view(), catalog), input, memory);
        Optional<PlanDrafts.Tried> draft = drafts.isEmpty() ? Optional.empty() : Optional.of(drafts.get(0));
        List<SituationReport.Candidate> shown = drafts.stream().filter(d -> d.problems().isEmpty()).limit(SHOWN_DRAFTS)
                .map(d -> new SituationReport.Candidate(Json.write(d.plan()), d.score(), d.plan().goal())).toList();

        Set<String> now = bases(input);
        Set<String> lost = new TreeSet<>(bases);
        lost.removeAll(now);
        bases = now;
        StrategistClient.Answer first = ask(input, memory, CallKind.DEEP, shown, lastRound(lost, memory), start);
        Optional<Plan> answer = first.plan();
        List<String> problems = answer.map(a -> problems(a.plan(), input, memory)).orElse(List.of());
        String source = "strategist";
        if (answer.isPresent() && !problems.isEmpty() && patience.minusNanos(System.nanoTime() - start).compareTo(REPAIR_TIME) > 0) {
            lastPlan = answer;
            Optional<Plan> repaired = ask(input, memory, CallKind.REPAIR, shown,
                    "Your plan for this round (above) was played out in the engine against opponents who do nothing, and it "
                            + "does not work. Fix exactly this:\n- " + String.join("\n- ", problems), start).plan();
            if (repaired.isPresent()) {
                List<String> left = problems(repaired.get().plan(), input, memory);
                if (left.size() < problems.size()) {
                    answer = repaired;
                    problems = left;
                    source = "strategist, repaired";
                }
            }
        }
        boolean draftWorks = draft.map(d -> d.problems().isEmpty()).orElse(false);
        String why = "";
        RoundPlan plan;
        if (answer.isPresent() && (problems.isEmpty() || !draftWorks)) {
            plan = answer.get().plan();
        } else {
            source = "draft";
            why = answer.isPresent() ? "its plan does not work: " + String.join("; ", problems) : first.why();
            plan = draft.map(PlanDrafts.Tried::plan).orElse(RoundPlan.empty());
        }
        lastPlan = Optional.of(new Plan(seat.leader(), input.seq(), CallKind.DEEP,
                answer.map(Plan::assumptions).orElseGet(() -> report(input, memory, CallKind.DEEP, List.of(), "", 0).assumptions()),
                plan, answer.map(Plan::usage).orElse(ai.api.Usage.NONE), ""));
        history.add(new Chosen(memory.round(), plan, source, why, problems, Duration.ofNanos(System.nanoTime() - start), drafts));
        return plan;
    }

    private List<String> problems(RoundPlan plan, SeatInput input, SeatMemory memory) {
        return trial.rehearse(plan, input, memory).problems();
    }

    private StrategistClient.Answer ask(SeatInput input, SeatMemory memory, CallKind kind, List<SituationReport.Candidate> shown,
                               String delta, long start) {
        Duration left = patience.minusNanos(System.nanoTime() - start);
        if (left.isNegative() || left.isZero()) {
            return StrategistClient.Answer.none("no time left to ask");
        }
        return client.ask(report(input, memory, kind, shown, delta, left.toMillis()), left);
    }

    private SituationReport report(SeatInput input, SeatMemory memory, CallKind kind, List<SituationReport.Candidate> shown,
                                   String delta, long deadlineMs) {
        return reports.build(input, memory, PolicyProfile.DEFAULT, new ReportBuilder.Extras(gameId, kind, Priority.URGENT,
                deadlineMs, lastPlan, new SituationReport.Budget(0, 0), delta, shown));
    }

    /** What the round before did to its plan, for the next report. */
    private String lastRound(Set<String> lost, SeatMemory memory) {
        if (executor == null) {
            return "";
        }
        String loss = lost.isEmpty() ? "" : "\nYou lost your base on " + String.join(" and ", lost) + " last round.";
        List<String> misses = executor.misses().stream().map(PlanExecutor.Miss::what).toList();
        return (misses.isEmpty() ? "Last round every order was carried out as written."
                : "Last round these parts of the plan could not be carried out:\n- " + String.join("\n- ", misses)) + battles(memory) + loss;
    }

    /** How last round's battles went, ours and those against us: a failed attack leaves no trace on the board. */
    private String battles(SeatMemory memory) {
        StringBuilder out = new StringBuilder();
        for (BattleLog.Battle b : memory.battles().lastRound()) {
            boolean ours = b.attacker().equals(seat);
            if (!ours && !b.defender().equals(seat)) {
                continue;
            }
            PlayerId other = ours ? b.defender() : b.attacker();
            out.append("\n- ").append(ours ? "Your" : other.leader() + "'s").append(" attack on ").append(b.planet().name()).append('/').append(b.area())
                    .append(b.taken() ? " took the area" : " failed").append("; you lost ").append(counted(b.lostBy(seat)))
                    .append(", ").append(other.leader()).append(" lost ").append(counted(b.lostBy(other))).append('.');
        }
        return out.isEmpty() ? "" : "\nBattles last round:" + out;
    }

    private static String counted(List<String> units) {
        return units.isEmpty() ? "nothing" : units.stream().distinct()
                .map(u -> units.stream().filter(u::equals).count() + " " + u).collect(Collectors.joining(" and "));
    }

    private Set<String> bases(SeatInput input) {
        Set<String> out = new TreeSet<>();
        new Board(input.view(), catalog).basesOf(seat).forEach(b -> out.add(b.planet().name() + "/" + b.areaIndex()));
        return out;
    }
}
