package ai.strategist.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.PlanSchema;
import ai.api.Usage;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Prompt;
import ai.strategist.fixtures.Reports;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** S2 done-when: the Claude adapter, exercised through a fake transport with canned JSON. */
class ClaudeStrategistTest {

    /** Returns one scripted result (or throws) and remembers every request. */
    static final class FakeTransport implements ClaudeTransport {
        final List<ClaudeRequest> requests = new ArrayList<>();
        ClaudeResult result;
        ProviderException failure;
        boolean closed;

        FakeTransport ok(String text) {
            result = new ClaudeResult("end_turn", text, new Usage("fake", 1000, 500, 0, 200), "req_ok");
            return this;
        }

        @Override
        public ClaudeResult send(ClaudeRequest request) throws ProviderException {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            return result;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static PlanRequest request(CallKind kind) {
        return new PlanRequest(Reports.report("player1", 42, kind), new Prompt("STATIC PREFIX", "slow", "volatile"));
    }

    @Test
    void aValidStructuredOutputBecomesAPlanWithUsageAndRequestId() throws Exception {
        FakeTransport t = new FakeTransport().ok(Reports.roundPlanJson());
        try (ClaudeStrategist s = new ClaudeStrategist(t, ModelPolicy.DEFAULT)) {
            PlanResponse r = s.plan(request(CallKind.DEEP)).get(5, TimeUnit.SECONDS);
            PlanResponse.Planned p = assertInstanceOf(PlanResponse.Planned.class, r);
            assertEquals(Reports.roundPlan(), p.plan().plan());
            assertEquals("player1", p.plan().seat());
            assertEquals(42, p.plan().basedOnSeq());
            assertEquals(CallKind.DEEP, p.plan().callKind());
            assertEquals("req_ok", p.plan().providerRequestId());
            assertEquals(1700, p.usage().total());
            assertEquals(Reports.report().assumptions(), p.plan().assumptions());
        }
        assertTrue(t.closed);
    }

    @Test
    void theRequestCarriesModelEffortTimeoutSchemaAndCacheablePrefixPerCallKind() {
        FakeTransport t = new FakeTransport().ok(Reports.roundPlanJson());
        ClaudeStrategist s = new ClaudeStrategist(t, ModelPolicy.DEFAULT, Runnable::run);
        s.call(request(CallKind.DEEP));
        s.call(request(CallKind.DRAFT));
        s.call(request(CallKind.STANCE));
        s.call(request(CallKind.REFLECTION));
        ClaudeRequest deep = t.requests.get(0);
        assertEquals(ModelPolicy.OPUS, deep.model());
        assertEquals(ModelPolicy.Effort.HIGH, deep.effort());
        assertTrue(deep.adaptiveThinking());
        assertEquals(Duration.ofSeconds(45), deep.timeout());
        assertEquals("STATIC PREFIX", deep.systemPrefix());
        assertEquals("slow\n\nvolatile", deep.userText());
        assertEquals(PlanSchema.text(), deep.schemaJson());
        ClaudeRequest draft = t.requests.get(1);
        assertEquals(ModelPolicy.SONNET, draft.model());
        assertEquals(ModelPolicy.Effort.LOW, draft.effort());
        assertEquals(Duration.ofSeconds(8), draft.timeout());
        assertEquals(ModelPolicy.SONNET, t.requests.get(2).model());
        ClaudeRequest reflection = t.requests.get(3);
        assertEquals(ModelPolicy.HAIKU, reflection.model());
        assertEquals(ModelPolicy.Effort.NONE, reflection.effort());
        assertTrue(!reflection.adaptiveThinking());
    }

    @Test
    void refusalStopReasonIsNoPlanButStillMetered() {
        FakeTransport t = new FakeTransport();
        t.result = new ClaudeResult("refusal", "", new Usage("fake", 900, 0, 0, 5), "req_r");
        PlanResponse r = new ClaudeStrategist(t, ModelPolicy.DEFAULT, Runnable::run).call(request(CallKind.DEEP));
        PlanResponse.NoPlan n = assertInstanceOf(PlanResponse.NoPlan.class, r);
        assertEquals("refusal", n.reason());
        assertEquals(905, n.usage().total());
    }

    @Test
    void truncatedOutputIsNoPlan() {
        FakeTransport t = new FakeTransport();
        t.result = new ClaudeResult("max_tokens", "{\"plays\":[", new Usage("fake", 900, 0, 0, 4000), "req_t");
        PlanResponse r = new ClaudeStrategist(t, ModelPolicy.DEFAULT, Runnable::run).call(request(CallKind.DEEP));
        assertTrue(assertInstanceOf(PlanResponse.NoPlan.class, r).reason().contains("max_tokens"));
    }

    @Test
    void providerErrorsAreNoPlan() {
        FakeTransport t = new FakeTransport();
        t.failure = new ClaudeTransport.ProviderException("overloaded_error: try later", 529);
        PlanResponse r = new ClaudeStrategist(t, ModelPolicy.DEFAULT, Runnable::run).call(request(CallKind.DRAFT));
        PlanResponse.NoPlan n = assertInstanceOf(PlanResponse.NoPlan.class, r);
        assertTrue(n.reason().startsWith("provider error 529"), n.reason());
        assertEquals(Usage.NONE, n.usage());
    }

    @Test
    void malformedAndInvalidPlansAreNoPlanWithAReason() {
        FakeTransport t = new FakeTransport().ok("{\"plays\": \"nope\"}");
        ClaudeStrategist s = new ClaudeStrategist(t, ModelPolicy.DEFAULT, Runnable::run);
        assertTrue(assertInstanceOf(PlanResponse.NoPlan.class, s.call(request(CallKind.DEEP))).reason().startsWith("malformed plan"));
        t.ok(Reports.roundPlanJson().replace("\"chau-sara\"", "\"korhal\""));
        PlanResponse.NoPlan invalid = assertInstanceOf(PlanResponse.NoPlan.class, s.call(request(CallKind.DEEP)));
        assertTrue(invalid.reason().startsWith("invalid plan: "), invalid.reason());
        assertTrue(invalid.reason().contains("unknown planet korhal"), invalid.reason());
        assertEquals(1700, invalid.usage().total(), "tokens are billed even for a useless plan");
    }

    @Test
    void modelPolicyReadsOverridesFromTheEnvironment() {
        ModelPolicy p = ModelPolicy.fromEnv(java.util.Map.of("SC_MODEL_DEEP", "claude-sonnet-5", "SC_MODEL_DRAFT", " "));
        assertEquals("claude-sonnet-5", p.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.HIGH, p.forKind(CallKind.DEEP).effort());
        assertEquals(ModelPolicy.SONNET, p.forKind(CallKind.DRAFT).model());
    }
}
