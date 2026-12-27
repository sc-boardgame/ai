package ai.strategist.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.Json;
import ai.api.PlanSchema;
import ai.api.Usage;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What goes over the wire to an OpenAI-compatible service and what is made of its answers, against a local server. */
class OpenAiTransportTest {

    private static final String KEY = "sk-proj-secret";

    private HttpServer api;
    private int status = 200;
    private String reply;
    private JsonNode sent;
    private String path;
    private String authorization;

    @BeforeEach
    void start() throws Exception {
        api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/", ex -> {
            path = ex.getRequestURI().getPath();
            authorization = ex.getRequestHeaders().getFirst("Authorization");
            sent = Json.read(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), JsonNode.class);
            byte[] body = reply.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        api.start();
    }

    @AfterEach
    void stop() {
        api.stop(0);
    }

    private LlmResult send(ModelPolicy.Effort effort, boolean cacheBreakpoints) throws LlmTransport.ProviderException {
        String url = "http://127.0.0.1:" + api.getAddress().getPort() + "/v1";
        try (OpenAiTransport transport = new OpenAiTransport(url, KEY, cacheBreakpoints)) {
            return transport.send(new LlmRequest("some-model", effort, true, "PREFIX", "USER", PlanSchema.text(), 8000, Duration.ofSeconds(5)));
        }
    }

    private static String answer(String message, String finish) {
        return """
                {"id":"chatcmpl-1","object":"chat.completion","created":1,"model":"some-model-2026-12-01",
                 "choices":[{"index":0,"message":%s,"finish_reason":"%s","logprobs":null}],
                 "usage":{"prompt_tokens":1000,"completion_tokens":200,"total_tokens":1200,
                          "prompt_tokens_details":{"cached_tokens":700,"cache_write_tokens":100}}}
                """.formatted(message, finish);
    }

    private static final String SAID = "{\"role\":\"assistant\",\"content\":\"{}\",\"refusal\":null}";

    @Test
    void openAiGetsTheSchemaTheEffortAndACacheBreakpointAfterThePrefix() throws Exception {
        reply = answer(SAID, "stop");
        LlmResult result = send(ModelPolicy.Effort.MEDIUM, true);

        assertEquals("/v1/chat/completions", path);
        assertEquals("Bearer " + KEY, authorization);
        assertEquals("some-model", sent.path("model").asText());
        assertEquals(8000, sent.path("max_completion_tokens").asInt());
        assertEquals("medium", sent.path("reasoning_effort").asText());
        assertEquals("explicit", sent.path("prompt_cache_options").path("mode").asText());
        JsonNode system = sent.path("messages").path(0);
        assertEquals("system", system.path("role").asText());
        assertEquals("PREFIX", system.path("content").path(0).path("text").asText());
        assertTrue(system.path("content").path(0).has("prompt_cache_breakpoint"));
        assertEquals("USER", sent.path("messages").path(1).path("content").asText());
        JsonNode format = sent.path("response_format");
        assertEquals("json_schema", format.path("type").asText());
        assertTrue(format.path("json_schema").path("strict").asBoolean());
        JsonNode schema = format.path("json_schema").path("schema");
        assertTrue(schema.path("properties").has("orders"));
        assertFalse(schema.has("$schema"));

        assertTrue(result.complete());
        assertEquals("{}", result.text());
        assertEquals("chatcmpl-1", result.requestId());
        assertEquals(new Usage("some-model", 200, 700, 100, 200), result.usage());
    }

    @Test
    void aCompatibleServiceGetsNoneOfOpenAisCacheFields() throws Exception {
        reply = answer(SAID, "stop");
        send(ModelPolicy.Effort.NONE, false);
        assertFalse(sent.has("prompt_cache_options"));
        assertFalse(sent.has("reasoning_effort"));
        assertEquals("PREFIX", sent.path("messages").path(0).path("content").asText());
    }

    @Test
    void thinkingThatOnlyTheTotalCountsIsMetered() throws Exception {
        reply = """
                {"id":"x","object":"chat.completion","created":1,"model":"m",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"{}"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":1000,"completion_tokens":200,"total_tokens":4200}}
                """;
        assertEquals(new Usage("some-model", 1000, 0, 0, 3200), send(ModelPolicy.Effort.LOW, false).usage());
    }

    @Test
    void refusedAndCutAnswersAreToldApart() throws Exception {
        reply = answer("{\"role\":\"assistant\",\"content\":null,\"refusal\":\"I can't.\"}", "stop");
        assertTrue(send(ModelPolicy.Effort.LOW, true).refused());
        reply = answer(SAID, "content_filter");
        assertTrue(send(ModelPolicy.Effort.LOW, true).refused());
        reply = answer(SAID, "length");
        assertTrue(send(ModelPolicy.Effort.LOW, true).truncated());
    }

    @Test
    void anErrorSaysWhatTheApiSaidWithoutTheKey() {
        status = 401;
        reply = "{\"error\":{\"message\":\"Incorrect API key provided: sk-proj-********cret.\",\"type\":\"invalid_request_error\"}}";
        LlmTransport.ProviderException e = assertThrows(LlmTransport.ProviderException.class, () -> send(ModelPolicy.Effort.LOW, true));
        assertEquals(401, e.status());
        assertEquals("Incorrect API key provided: ***.", e.getMessage());

        // Google's shape.
        status = 400;
        reply = "[{\"error\":{\"code\":400,\"message\":\"Please pass a valid API key\",\"status\":\"INVALID_ARGUMENT\"}}]";
        assertEquals("Please pass a valid API key",
                assertThrows(LlmTransport.ProviderException.class, () -> send(ModelPolicy.Effort.LOW, false)).getMessage());
    }
}
