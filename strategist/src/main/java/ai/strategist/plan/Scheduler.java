package ai.strategist.plan;

import ai.api.CallKind;
import ai.api.Plan;
import ai.api.PlanValidator;
import ai.api.Priority;
import ai.api.SituationReport;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Strategist;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * The single-flight background planner of docs/architecture.md §5.10: one call in flight per seat
 * and call kind; a newer situation for the same seat and kind cancels the older; an {@code urgent}
 * report pre-empts the seat's background work; a call whose assumptions a newer situation has
 * invalidated is cancelled; at most one background deep plan and one repair per round plus a
 * bounded number of urgent re-plans, so the cost ceiling of §5.10 holds. Plans that arrive are
 * published into the seat's {@link PlanCache}, choices only if they name options there are; whether
 * a plan is any good the seat finds out, which can send it back; {@link #await} is the long-poll
 * primitive of §7.5. Thread-safe; the strategist's futures complete on their own threads.
 */
public final class Scheduler implements AutoCloseable {

    /** Per (seat, round) call limits; urgent calls — everything a turn waits for — have their own allowance, far above what a round needs. */
    public record Limits(int backgroundDeepPerRound, int backgroundRepairPerRound, int urgentPerRound) {
        public static final Limits DEFAULT = new Limits(1, 1, 60);
    }

    /** The answer to {@link #submit}. */
    public sealed interface Outcome {
        record Accepted(String key) implements Outcome { }

        /** Idempotent: the same seat, seq and kind is already in flight or answered. */
        record Duplicate(String key) implements Outcome { }

        record Rejected(String key, String reason) implements Outcome { }
    }

    /** Counters for {@code /metrics}. */
    public record Stats(long submitted, long duplicates, long rejected, long cancelled, long planned, long noPlan,
                        long latencyMsTotal, Map<String, Long> noPlanReasons) {
    }

    private final class InFlight {
        final SituationReport report;
        final long startedAt;
        CompletableFuture<PlanResponse> future;

        InFlight(SituationReport report, long startedAt) {
            this.report = report;
            this.startedAt = startedAt;
        }
    }

    private final Strategist strategist;
    private final Function<SituationReport, PlanRequest> requests;
    private final Clock clock;
    private final Limits limits;
    private final Object lock = new Object();
    private final Map<String, InFlight> inFlight = new HashMap<>();      // key -> call
    private final Map<String, String> answered = new HashMap<>();        // key -> reason or "planned"
    private final Map<String, PlanCache> caches = new LinkedHashMap<>(); // seat -> cache
    private final Map<String, Integer> calls = new HashMap<>();          // seat#round#bucket -> count
    private long submitted;
    private long duplicates;
    private long rejected;
    private long cancelled;
    private long planned;
    private long noPlan;
    private long latencyMsTotal;
    private final Map<String, Long> noPlanReasons = new HashMap<>();

    public Scheduler(Strategist strategist, Function<SituationReport, PlanRequest> requests, Clock clock, Limits limits) {
        this.strategist = strategist;
        this.requests = requests;
        this.clock = clock;
        this.limits = limits;
    }

    public Scheduler(Strategist strategist, Function<SituationReport, PlanRequest> requests) {
        this(strategist, requests, Clock.systemUTC(), Limits.DEFAULT);
    }

    public PlanCache cache(String seat) {
        synchronized (lock) {
            return caches.computeIfAbsent(seat, s -> new PlanCache());
        }
    }

    public Outcome submit(SituationReport report) {
        String key = report.key();
        PlanRequest request;
        InFlight call;
        synchronized (lock) {
            submitted++;
            if (inFlight.containsKey(key) || answered.containsKey(key)) {
                duplicates++;
                return new Outcome.Duplicate(key);
            }
            String bucket = bucket(report);
            String counter = report.seat() + "#" + report.assumptions().round() + "#" + bucket;
            int used = calls.getOrDefault(counter, 0);
            int allowed = switch (bucket) {
                case "deep" -> limits.backgroundDeepPerRound();
                case "repair" -> limits.backgroundRepairPerRound();
                default -> limits.urgentPerRound();
            };
            if (used >= allowed) {
                rejected++;
                return new Outcome.Rejected(key, "round budget spent for " + bucket + " calls (" + allowed + " per round)");
            }
            // A newer situation for the same seat and kind cancels the older one; an urgent report
            // pre-empts the seat's background work; a call whose assumptions no longer hold is cancelled.
            for (InFlight other : new ArrayList<>(inFlight.values())) {
                if (!other.report.seat().equals(report.seat())) {
                    continue;
                }
                boolean sameKind = other.report.callKind() == report.callKind() && other.report.seq() < report.seq();
                boolean preempted = report.priority() == Priority.URGENT && other.report.priority() == Priority.BACKGROUND;
                boolean invalidated = !other.report.assumptions().holdFor(report.assumptions(), List.of());
                if (sameKind || preempted || invalidated) {
                    cancel(other, sameKind ? "superseded" : preempted ? "pre-empted" : "invalidated");
                }
            }
            calls.put(counter, used + 1);
            call = new InFlight(report, clock.millis());
            inFlight.put(key, call);
            request = requests.apply(report);
        }
        CompletableFuture<PlanResponse> future;
        try {
            future = strategist.plan(request);
        } catch (RuntimeException e) {
            future = CompletableFuture.completedFuture(PlanResponse.NoPlan.of("strategist threw " + e.getClass().getSimpleName()));
        }
        synchronized (lock) {
            call.future = future;
        }
        future.whenComplete((response, error) -> complete(call, response, error));
        return new Outcome.Accepted(key);
    }

    private static String bucket(SituationReport report) {
        if (report.priority() == Priority.URGENT) {
            return "urgent";
        }
        return switch (report.callKind()) {
            case DEEP -> "deep";
            case REPAIR, REVISE, CHOICE -> "repair";
        };
    }

    private void cancel(InFlight call, String why) {
        String key = call.report.key();
        inFlight.remove(key);
        answered.put(key, "cancelled: " + why);
        cancelled++;
        if (call.future != null) {
            call.future.cancel(true);
        }
        lock.notifyAll();
    }

    private void complete(InFlight call, PlanResponse response, Throwable error) {
        synchronized (lock) {
            String key = call.report.key();
            if (inFlight.get(key) != call) {
                return; // cancelled meanwhile
            }
            inFlight.remove(key);
            latencyMsTotal += Math.max(0, clock.millis() - call.startedAt);
            if (error != null) {
                noPlan++;
                noPlanReasons.merge("error", 1L, Long::sum);
                answered.put(key, "error: " + error.getClass().getSimpleName());
            } else if (response instanceof PlanResponse.Planned p) {
                List<String> problems = call.report.callKind() == CallKind.CHOICE ? PlanValidator.validate(p.plan(), call.report) : List.of();
                if (problems.isEmpty()) {
                    planned++;
                    cache(call.report.seat()).store(p.plan());
                    answered.put(key, "planned");
                } else {
                    noPlan++;
                    noPlanReasons.merge("invalid", 1L, Long::sum);
                    answered.put(key, "invalid: " + String.join("; ", problems));
                }
            } else if (response instanceof PlanResponse.NoPlan n) {
                noPlan++;
                noPlanReasons.merge(n.reason().split(":")[0].trim(), 1L, Long::sum);
                answered.put(key, n.reason());
            }
            lock.notifyAll();
        }
    }

    /**
     * Long-polls for the plan answering {@code (seat, seq, kind)}: returns it as soon as it exists,
     * or empty once the call has ended without one or {@code timeout} has elapsed.
     */
    public Optional<Plan> await(String seat, long seq, CallKind kind, Duration timeout) throws InterruptedException {
        String key = seat + "#" + seq + "#" + kind.wire();
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (lock) {
            while (true) {
                Optional<Plan> plan = cache(seat).byKey(seat, seq, kind);
                if (plan.isPresent()) {
                    return plan;
                }
                if (!inFlight.containsKey(key)) {
                    return Optional.empty(); // never submitted, cancelled, or ended without a plan
                }
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return Optional.empty();
                }
                lock.wait(Math.max(1, left / 1_000_000));
            }
        }
    }

    /** The newest plan of a seat, regardless of assumptions (the restarted brain's fallback). */
    public Optional<Plan> latest(String seat) {
        return cache(seat).latest().map(PlanCache.Version::plan);
    }

    /** Why a submitted situation ended as it did, once it has. */
    public Optional<String> outcomeOf(String key) {
        synchronized (lock) {
            return Optional.ofNullable(answered.get(key));
        }
    }

    /** Why {@link #await} came back without a plan, in words a player can be shown. */
    public String whyNoPlan(String seat, long seq, CallKind kind) {
        String key = seat + "#" + seq + "#" + kind.wire();
        return outcomeOf(key).orElse(inFlight(key) ? "no answer in time" : "never asked");
    }

    public boolean inFlight(String key) {
        synchronized (lock) {
            return inFlight.containsKey(key);
        }
    }

    public Stats stats() {
        synchronized (lock) {
            return new Stats(submitted, duplicates, rejected, cancelled, planned, noPlan, latencyMsTotal, Map.copyOf(noPlanReasons));
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            for (InFlight call : new ArrayList<>(inFlight.values())) {
                cancel(call, "closed");
            }
        }
    }
}
