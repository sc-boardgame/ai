package ai.strategist.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.PlanSchema;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The SDK request is shaped as §5.6.1 says, checked without a network. */
class AnthropicTransportTest {

    private static final String OPUS = Provider.ANTHROPIC.defaultModel();

    private static final LlmRequest SMALL = new LlmRequest(OPUS, ModelPolicy.Effort.LOW, true, "", "USER",
            PlanSchema.text(), 100, Duration.ofSeconds(5));

    @Test
    void paramsCarrySchemaEffortThinkingAndACachedSystemPrefix() {
        LlmRequest req = new LlmRequest(OPUS, ModelPolicy.Effort.HIGH, true, "PREFIX", "USER",
                PlanSchema.text(), 8000, Duration.ofSeconds(45));
        MessageCreateParams p = AnthropicTransport.params(req);
        assertEquals(OPUS, p.model().asString());
        assertEquals(8000, p.maxTokens());
        OutputConfig output = p.outputConfig().orElseThrow();
        assertEquals(OutputConfig.Effort.HIGH, output.effort().orElseThrow());
        String schema = output.format().orElseThrow().schema().toString();
        assertTrue(schema.contains("orders"), schema);
        assertTrue(!schema.contains("$schema"), "the meta-schema declaration is not sent");
        assertTrue(p.thinking().isPresent());
        assertTrue(p.system().isPresent());
        String system = p.system().get().toString();
        assertTrue(system.contains("PREFIX") && system.contains("ephemeral"), system);
        assertEquals(1, p.messages().size());
    }

    @Test
    void aCallWithoutEffortOrThinkingSendsNeitherNorAnEmptySystem() {
        LlmRequest req = new LlmRequest("claude-haiku-4-5", ModelPolicy.Effort.NONE, false, "", "USER",
                PlanSchema.text(), 1500, Duration.ofSeconds(15));
        MessageCreateParams p = AnthropicTransport.params(req);
        assertTrue(p.outputConfig().orElseThrow().effort().isEmpty());
        assertTrue(p.thinking().isEmpty());
        assertTrue(p.system().isEmpty());
    }

    @Test
    void aRefusedCallSaysWhatTheApiSaid() throws Exception {
        HttpServer api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/", ex -> {
            byte[] body = ("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                    + "\"message\":\"Your credit balance is too low.\"}}").getBytes(StandardCharsets.UTF_8);
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(400, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        api.start();
        String url = "http://127.0.0.1:" + api.getAddress().getPort();
        try (AnthropicTransport transport = new AnthropicTransport(AnthropicOkHttpClient.builder().apiKey("sk-ant-test").baseUrl(url).build())) {
            LlmTransport.ProviderException e = assertThrows(LlmTransport.ProviderException.class, () -> transport.send(SMALL));
            assertEquals(400, e.status());
            assertEquals("Your credit balance is too low.", e.getMessage());
        } finally {
            api.stop(0);
        }
    }

    @Test
    void aKeyThatCannotBeSentIsNotQuoted() {
        String message = assertThrows(LlmTransport.ProviderException.class, () -> {
            try (AnthropicTransport transport = AnthropicTransport.withApiKey("sk-ant-secret\nrest")) {
                transport.send(SMALL);
            }
        }).getMessage();
        assertFalse(message.contains("secret") || message.contains("rest"), message);
    }
}
