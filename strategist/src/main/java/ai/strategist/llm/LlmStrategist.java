package ai.strategist.llm;

import ai.api.CallKind;
import ai.api.Choice;
import ai.api.GameReview;
import ai.api.Json;
import ai.api.NoteChange;
import ai.api.Plan;
import ai.api.PlanSchema;
import ai.api.PlanValidator;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.api.TableTalk;
import ai.api.Usage;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Prompt;
import ai.strategist.ReviewResponse;
import ai.strategist.Strategist;
import ai.strategist.TalkResponse;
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
    /** The key has no access to the chat's small model. */
    private volatile boolean noChatModel;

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
        Reply reply = send(policy.forKind(report.callKind()), request.prompt(), PlanSchema.text(report.callKind()));
        Usage usage = reply.usage();
        if (!reply.failure().isEmpty()) {
            return new PlanResponse.NoPlan(reply.failure(), usage);
        }
        Plan plan;
        try {
            boolean choice = report.callKind() == CallKind.CHOICE;
            plan = new Plan(report.seat(), report.seq(), report.callKind(), report.assumptions(),
                    choice ? RoundPlan.empty() : Json.read(reply.text(), RoundPlan.class),
                    choice ? Json.read(reply.text(), Choice.class) : Choice.NONE, usage, reply.requestId());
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
    public ReviewResponse review(GameReview review, Prompt prompt) {
        Reply reply = send(policy.forReview(), prompt, PlanSchema.review());
        if (!reply.failure().isEmpty()) {
            return new ReviewResponse(GameReview.Answer.none(reply.failure()), reply.usage());
        }
        try {
            return new ReviewResponse(GameReview.Answer.of(Json.read(reply.text(), Changes.class).changes()), reply.usage());
        } catch (IllegalArgumentException e) {
            return new ReviewResponse(GameReview.Answer.none("malformed review: " + e.getMessage()), reply.usage());
        }
    }

    private record Changes(List<NoteChange> changes) {
        private Changes {
            changes = changes == null ? List.of() : List.copyOf(changes);
        }
    }

    @Override
    public TalkResponse talk(TableTalk talk, Prompt prompt) {
        ModelPolicy.Call call = policy.forTalk();
        Reply reply = send(noChatModel ? onThePlansModel(call) : call, prompt, PlanSchema.talk());
        if (!noChatModel && (reply.status() == 403 || reply.status() == 404)) {
            noChatModel = true;
            reply = send(onThePlansModel(call), prompt, PlanSchema.talk());
        }
        if (!reply.failure().isEmpty()) {
            return new TalkResponse(TableTalk.Answer.none(reply.failure()), reply.usage());
        }
        try {
            Said said = Json.read(reply.text(), Said.class);
            // A small model likes to talk: what it says to messages it finds are not for it is dropped here.
            boolean speaks = !talk.asked() || !talk.moment().isEmpty() || said.concernsUs();
            return new TalkResponse(new TableTalk.Answer(speaks ? said.say() : "", said.concernsUs() ? said.hint() : "", "", false), reply.usage());
        } catch (IllegalArgumentException e) {
            return new TalkResponse(TableTalk.Answer.none("malformed answer: " + e.getMessage()), reply.usage());
        }
    }

    private ModelPolicy.Call onThePlansModel(ModelPolicy.Call c) {
        return new ModelPolicy.Call(policy.forKind(CallKind.DEEP).model(), c.effort(), c.adaptiveThinking(), c.timeout(), c.maxTokens());
    }

    private record Said(String concerns, String say, String hint) {
        boolean concernsUs() {
            return "you".equals(concerns) || "about_you".equals(concerns);
        }
    }

    /** What came back: the whole text, or why there is none, with the HTTP status if the provider refused. */
    private record Reply(String text, Usage usage, String requestId, String failure, int status) {
    }

    private Reply send(ModelPolicy.Call call, Prompt prompt, String schema) {
        LlmResult result;
        try {
            result = transport.send(new LlmRequest(call.model(), call.effort(), call.adaptiveThinking(), prompt.staticPrefix(), prompt.userText(),
                    schema, call.maxTokens(), call.timeout()));
        } catch (LlmTransport.ProviderException e) {
            return new Reply("", Usage.NONE, "",
                    "the " + provider + " API " + (e.status() > 0 ? "refused (" + e.status() + "): " : "could not be reached: ") + e.getMessage(), e.status());
        } catch (RuntimeException e) {
            return new Reply("", Usage.NONE, "", "provider failure: " + e.getClass().getSimpleName() + ": " + e.getMessage(), 0);
        }
        String failure = result.refused() ? "refusal" : result.truncated() ? "output truncated at max_tokens"
                : result.complete() ? "" : "stopped: " + result.stopReason();
        return new Reply(result.text(), result.usage(), result.requestId(), failure, 0);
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
