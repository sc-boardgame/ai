package ai.strategist.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import ai.api.GameReview;
import ai.api.NoteChange;
import ai.api.Notebook;
import ai.api.PlanSchema;
import ai.api.TableTalk;
import ai.api.Usage;
import ai.strategist.BudgetedStrategist;
import ai.strategist.PlanRequest;
import ai.strategist.PlanResponse;
import ai.strategist.Prompt;
import ai.strategist.TokenMeter;
import ai.strategist.fixtures.Reports;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** S2 done-when: the provider adapter, exercised through a fake transport with canned JSON. */
class LlmStrategistTest {

    private static final String OPUS = Provider.ANTHROPIC.defaultModel();
    private static final ModelPolicy POLICY = ModelPolicy.of(OPUS, Provider.ANTHROPIC.chatModel());

    /** Returns one scripted result (or throws) and remembers every request. */
    static final class FakeTransport implements LlmTransport {
        final List<LlmRequest> requests = new ArrayList<>();
        LlmResult result;
        ProviderException failure;
        boolean closed;

        FakeTransport ok(String text) {
            result = new LlmResult("end_turn", text, new Usage("fake", 1000, 500, 0, 200), "req_ok");
            return this;
        }

        @Override
        public LlmResult send(LlmRequest request) throws ProviderException {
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
        try (LlmStrategist s = new LlmStrategist("Claude", t, POLICY)) {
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
        LlmStrategist s = new LlmStrategist("Claude", t, POLICY, Runnable::run);
        s.call(request(CallKind.DEEP));
        s.call(request(CallKind.REPAIR));
        LlmRequest deep = t.requests.get(0);
        assertEquals(OPUS, deep.model());
        assertEquals(ModelPolicy.Effort.MEDIUM, deep.effort());
        assertTrue(deep.adaptiveThinking());
        assertEquals(Duration.ofSeconds(60), deep.timeout());
        assertEquals("STATIC PREFIX", deep.systemPrefix());
        assertEquals("slow\n\nvolatile", deep.userText());
        assertEquals(PlanSchema.text(), deep.schemaJson());
        LlmRequest repair = t.requests.get(1);
        assertEquals(deep.model(), repair.model(), "the repair reads the prompt cache the plan wrote");
        assertEquals(deep.systemPrefix(), repair.systemPrefix());
        assertEquals(ModelPolicy.Effort.LOW, repair.effort());
        assertEquals(Duration.ofSeconds(30), repair.timeout());
    }

    @Test
    void aReviewCountsTowardsTheTokenLimitAndStopsAtIt() {
        FakeTransport t = new FakeTransport().ok("{\"changes\":[{\"action\":\"CONFIRM\",\"note\":7,\"other\":0,\"section\":\"battles\","
                + "\"ruleset\":\"ANY\",\"text\":\"\",\"because\":\"round 2\"}]}");
        TokenMeter meter = new TokenMeter(1500);
        BudgetedStrategist s = new BudgetedStrategist(new LlmStrategist("Claude", t, POLICY, Runnable::run), meter);
        GameReview game = new GameReview("g", "player1", "KERRIGAN", List.of("RAYNOR"), true, "", Notebook.EMPTY);
        Prompt prompt = new Prompt("STATIC PREFIX", "", "the game");
        assertEquals(List.of(new NoteChange(NoteChange.Action.CONFIRM, 7, 0, "battles", Notebook.Scope.ANY, "", "round 2")),
                s.review(game, prompt).answer().changes());
        LlmRequest sent = t.requests.get(0);
        assertEquals(OPUS, sent.model());
        assertEquals("STATIC PREFIX", sent.systemPrefix(), "the prefix of the game, still cached");
        assertEquals("the game", sent.userText());
        assertEquals(PlanSchema.review(), sent.schemaJson());
        assertEquals(1700, meter.game("g").total());

        t.ok("{\"changes\":");
        assertTrue(s.review(game, prompt).answer().why().startsWith("malformed review"));
        assertEquals("token cap reached for game g", s.review(game, prompt).answer().why());
        assertEquals(2, t.requests.size());
        assertEquals(3400, meter.game("g").total());
        t.failure = new LlmTransport.ProviderException("no credit", 402, null);
        assertEquals("the Claude API refused (402): no credit", new LlmStrategist("Claude", t, POLICY, Runnable::run).review(game, prompt).answer().why());
    }

    @Test
    void theChatHasItsOwnPromptAndOnlyItsShareOfTheTokenLimit() {
        FakeTransport t = new FakeTransport().ok("{\"concerns\":\"you\",\"say\":\"Nice try.\",\"hint\":\"player2 says Char is open\"}");
        TokenMeter meter = new TokenMeter(9_000);
        BudgetedStrategist s = new BudgetedStrategist(new LlmStrategist("Claude", t, POLICY, Runnable::run), meter);
        TableTalk talk = talk("g", "");
        Prompt prompt = new Prompt("the chat's rules", "", "the chat");
        assertEquals(new TableTalk.Answer("Nice try.", "player2 says Char is open", "", false), s.talk(talk, prompt).answer());
        LlmRequest sent = t.requests.get(0);
        assertEquals("the chat's rules", sent.systemPrefix());
        assertEquals(PlanSchema.talk(), sent.schemaJson());
        assertEquals(ModelPolicy.Effort.MEDIUM, sent.effort());
        assertEquals("claude-haiku-5-5", sent.model());

        t.ok("not json");
        assertTrue(s.talk(talk, prompt).answer().why().startsWith("malformed answer"));
        assertEquals(3400, meter.game("g").total(), "counts towards the game's limit");
        assertTrue(s.talk(talk, prompt).answer().spent(), "a quarter of the limit is used up");
        assertEquals(2, t.requests.size());
        assertFalse(meter.exhausted("g"), "the rest is for playing");

        meter.add("other", "player1", new Usage("fake", 9_000, 0, 0, 0));
        TableTalk late = talk("other", "");
        assertTrue(s.talk(late, prompt).answer().spent(), "nor does it go on when the game's limit is reached");
        assertEquals(2, t.requests.size());
    }

    @Test
    void theChatStaysOutOfWhatDoesNotConcernIt() {
        FakeTransport t = new FakeTransport();
        LlmStrategist s = new LlmStrategist("Claude", t, POLICY, Runnable::run);
        Prompt prompt = new Prompt("rules", "", "chat");
        for (String concerns : List.of("others", "nobody")) {
            t.ok("{\"concerns\":\"" + concerns + "\",\"say\":\"Ha!\",\"hint\":\"Char is open\"}");
            assertEquals(new TableTalk.Answer("", "", "", false), s.talk(talk("g", ""), prompt).answer(), concerns);
            assertEquals("Ha!", s.talk(talk("g", "You lost a battle."), prompt).answer().say(), "it may still comment on what happened to it");
        }
        t.ok("{\"concerns\":\"about_you\",\"say\":\"\",\"hint\":\"player1 wants to attack\"}");
        assertEquals("player1 wants to attack", s.talk(talk("g", ""), prompt).answer().hint());
    }

    private static TableTalk talk(String game, String moment) {
        return new TableTalk(game, "player1", "AI", List.of("player2"), List.of(),
                new TableTalk.Table(true, Map.of("player1", "KERRIGAN", "player2", "RAYNOR"), "the board", ""), moment,
                moment.isEmpty() ? List.of(new TableTalk.Line("player2", false, true, "hi")) : List.of(), List.of(), false);
    }

    @Test
    void theChatFallsBackToThePlansModelWhereTheSmallOneIsNotOffered() {
        FakeTransport t = new FakeTransport();
        t.failure = new LlmTransport.ProviderException("no such model", 404, null);
        LlmStrategist s = new LlmStrategist("Claude", t, POLICY, Runnable::run);
        TableTalk talk = talk("g", "");
        Prompt prompt = new Prompt("rules", "", "chat");
        assertTrue(s.talk(talk, prompt).answer().why().contains("404"));
        t.failure = null;
        t.ok("{\"concerns\":\"you\",\"say\":\"Hi.\",\"hint\":\"\"}");
        assertEquals("Hi.", s.talk(talk, prompt).answer().say());
        assertEquals(List.of("claude-haiku-5-5", OPUS, OPUS), t.requests.stream().map(LlmRequest::model).toList());
    }

    @Test
    void refusalStopReasonIsNoPlanButStillMetered() {
        FakeTransport t = new FakeTransport();
        t.result = new LlmResult("refusal", "", new Usage("fake", 900, 0, 0, 5), "req_r");
        PlanResponse r = new LlmStrategist("Claude", t, POLICY, Runnable::run).call(request(CallKind.DEEP));
        PlanResponse.NoPlan n = assertInstanceOf(PlanResponse.NoPlan.class, r);
        assertEquals("refusal", n.reason());
        assertEquals(905, n.usage().total());
    }

    @Test
    void anAnswerThatBrokeTheSchemaIsNoPlan() {
        FakeTransport t = new FakeTransport();
        t.result = new LlmResult("schema_enforcement_failed", Reports.roundPlanJson(), new Usage("fake", 900, 0, 0, 50), "req_s");
        PlanResponse r = new LlmStrategist("Claude", t, POLICY, Runnable::run).call(request(CallKind.DEEP));
        assertTrue(assertInstanceOf(PlanResponse.NoPlan.class, r).reason().contains("schema_enforcement_failed"));
    }

    @Test
    void truncatedOutputIsNoPlan() {
        FakeTransport t = new FakeTransport();
        t.result = new LlmResult("max_tokens", "{\"orders\":[", new Usage("fake", 900, 0, 0, 4000), "req_t");
        PlanResponse r = new LlmStrategist("Claude", t, POLICY, Runnable::run).call(request(CallKind.DEEP));
        assertTrue(assertInstanceOf(PlanResponse.NoPlan.class, r).reason().contains("max_tokens"));
    }

    @Test
    void providerErrorsAreNoPlan() {
        FakeTransport t = new FakeTransport();
        t.failure = new LlmTransport.ProviderException("overloaded_error: try later", 529);
        PlanResponse r = new LlmStrategist("Claude", t, POLICY, Runnable::run).call(request(CallKind.REPAIR));
        PlanResponse.NoPlan n = assertInstanceOf(PlanResponse.NoPlan.class, r);
        assertTrue(n.reason().startsWith("the Claude API refused (529)"), n.reason());
        assertEquals(Usage.NONE, n.usage());
    }

    @Test
    void malformedAndInvalidPlansAreNoPlanWithAReason() {
        FakeTransport t = new FakeTransport().ok("{\"orders\": \"nope\"}");
        LlmStrategist s = new LlmStrategist("Claude", t, POLICY, Runnable::run);
        assertTrue(assertInstanceOf(PlanResponse.NoPlan.class, s.call(request(CallKind.DEEP))).reason().startsWith("malformed plan"));
        t.ok(Reports.roundPlanJson().replace("\"chau-sara\"", "\"korhal\""));
        PlanResponse.NoPlan invalid = assertInstanceOf(PlanResponse.NoPlan.class, s.call(request(CallKind.DEEP)));
        assertTrue(invalid.reason().startsWith("invalid plan: "), invalid.reason());
        assertTrue(invalid.reason().contains("unknown planet"), invalid.reason());
        assertEquals(1700, invalid.usage().total(), "tokens are billed even for a useless plan");
    }
}
