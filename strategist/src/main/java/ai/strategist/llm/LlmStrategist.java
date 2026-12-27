package ai.strategist.llm;

import ai.api.CallKind;
import ai.api.Choice;
import ai.api.Json;
import ai.api.Plan;
import ai.api.PlanSchema;
import ai.api.PlanValidator;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.Usage;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Strategist;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The adapter for a model provider (docs/architecture.md §5.6.1): sends the assembled prompt with the plan
 * schema for structured output, the per-call-kind model and effort of {@link ModelPolicy} and a
 * cache breakpoint after the static prefix, and returns the parsed plan plus usage. Every failure
 * is a {@link PlanResponse.NoPlan} with its reason — a refusal stop reason, a truncated output, an
 * API error, a timeout, a malformed or invalid plan — so the scheduler treats it as "no plan this
 * round". Calls run on the given executor so the future can be waited on or cancelled.
 */
public final class LlmStrategist implements Strategist, AutoCloseable {

    private final String provider;
    private final LlmTransport transport;
    private final ModelPolicy policy;
    private final Executor executor;
    private final ExecutorService owned;

    /** {@code provider} is the name people know the service by; failures are reported with it. */
    public LlmStrategist(String provider, LlmTransport transport, ModelPolicy policy, Executor executor) {
        this.provider = provider;
        this.transport = transport;
        this.policy = policy;
        this.executor = executor;
        this.owned = null;
    }

    /** Runs calls on its own virtual-thread executor. */
    public LlmStrategist(String provider, LlmTransport transport, ModelPolicy policy) {
        this.provider = provider;
        this.transport = transport;
        this.policy = policy;
        this.owned = Executors.newVirtualThreadPerTaskExecutor();
        this.executor = owned;
    }

    @Override
    public CompletableFuture<PlanResponse> plan(PlanRequest request) {
        return CompletableFuture.supplyAsync(() -> call(request), executor);
    }

    /** One synchronous call; public so a fake transport can be exercised without an executor. */
    public PlanResponse call(PlanRequest request) {
        SituationReport report = request.report();
        ModelPolicy.Call call = policy.forKind(report.callKind());
        LlmRequest wire = new LlmRequest(call.model(), call.effort(), call.adaptiveThinking(),
                request.prompt().staticPrefix(), request.prompt().userText(), PlanSchema.text(report.callKind()), call.maxTokens(),
                call.timeout());
        LlmResult result;
        try {
            result = transport.send(wire);
        } catch (LlmTransport.ProviderException e) {
            return PlanResponse.NoPlan.of("the " + provider + " API " + (e.status() > 0 ? "refused (" + e.status() + "): " : "could not be reached: ") + e.getMessage());
        } catch (RuntimeException e) {
            return PlanResponse.NoPlan.of("provider failure: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        Usage usage = result.usage();
        if (result.refused()) {
            return new PlanResponse.NoPlan("refusal", usage);
        }
        if (result.truncated()) {
            return new PlanResponse.NoPlan("output truncated at max_tokens", usage);
        }
        if (!result.complete()) {
            return new PlanResponse.NoPlan("stopped: " + result.stopReason(), usage);
        }
        Plan plan;
        try {
            boolean choice = report.callKind() == CallKind.CHOICE;
            plan = new Plan(report.seat(), report.seq(), report.callKind(), report.assumptions(),
                    choice ? RoundPlan.empty() : Json.read(result.text(), RoundPlan.class),
                    choice ? Json.read(result.text(), Choice.class) : Choice.NONE, usage, result.requestId());
        } catch (IllegalArgumentException e) {
            return new PlanResponse.NoPlan("malformed plan: " + e.getMessage(), usage);
        }
        List<String> problems = PlanValidator.validate(plan, report);
        if (!problems.isEmpty()) {
            return new PlanResponse.NoPlan("invalid plan: " + String.join("; ", problems), usage);
        }
        return new PlanResponse.Planned(plan);
    }

    @Override
    public String name() {
        return provider;
    }

    @Override
    public void close() {
        if (owned != null) {
            owned.shutdownNow();
        }
        transport.close();
    }
}
