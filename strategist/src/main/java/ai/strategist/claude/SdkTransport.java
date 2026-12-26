package ai.strategist.claude;

import ai.api.Json;
import ai.api.Usage;
import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.RequestOptions;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.JsonOutputFormat;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link ClaudeTransport} on the official Anthropic Java SDK (docs/architecture.md §5.6.1):
 * {@code messages.create} with the system prefix as one cache-controlled text block, the user
 * turn, {@code output_config.format} carrying the plan schema, {@code output_config.effort} and
 * adaptive thinking per the {@link ModelPolicy}, and a per-request timeout. The SDK's default
 * retries cover 429/5xx. The client is built from the environment ({@code ANTHROPIC_API_KEY}).
 */
public final class SdkTransport implements ClaudeTransport {

    private final AnthropicClient client;

    public SdkTransport(AnthropicClient client) {
        this.client = client;
    }

    /** A client reading {@code ANTHROPIC_API_KEY} (and the usual proxy variables) from the environment. */
    public static SdkTransport fromEnv() {
        return new SdkTransport(AnthropicOkHttpClient.fromEnv());
    }

    public static SdkTransport withApiKey(String apiKey) {
        return new SdkTransport(AnthropicOkHttpClient.builder().apiKey(apiKey).build());
    }

    @Override
    public ClaudeResult send(ClaudeRequest request) throws ProviderException {
        MessageCreateParams params = params(request);
        RequestOptions options = RequestOptions.builder().timeout(request.timeout()).build();
        Message message;
        try {
            message = client.messages().create(params, options);
        } catch (AnthropicServiceException e) {
            throw new ProviderException(said(e), e.statusCode(), e);
        } catch (AnthropicIoException e) {
            throw new ProviderException("connection: " + e.getMessage(), 0, e);
        } catch (RuntimeException e) {
            throw new ProviderException(e.getClass().getSimpleName() + ": " + withoutKey(String.valueOf(e.getMessage())), 0, e);
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : message.content()) {
            block.text().ifPresent(t -> text.append(t.text()));
        }
        com.anthropic.models.messages.Usage u = message.usage();
        Usage usage = new Usage(message.model().asString(), u.inputTokens(), u.cacheReadInputTokens().orElse(0L),
                u.cacheCreationInputTokens().orElse(0L), u.outputTokens());
        String stop = message.stopReason().map(s -> s.asString()).orElse("end_turn");
        return new ClaudeResult(stop, text.toString(), usage, message.id());
    }

    /** What the API gives as the reason, such as a key it does not know or an account without credit. */
    private static String said(AnthropicServiceException e) {
        Map<?, ?> body = e.body().convert(Map.class);
        return body != null && body.get("error") instanceof Map<?, ?> error && error.get("message") instanceof String message
                ? message : withoutKey(String.valueOf(e.getMessage()));
    }

    /** The HTTP client quotes a header it cannot send, and that header is the key. */
    static String withoutKey(String message) {
        return message.replaceAll("(?s)(x-api-key value: ).*|sk-ant-\\S+", "$1***");
    }

    /** The request as the SDK sends it; separated so it can be checked without a network. */
    public static MessageCreateParams params(ClaudeRequest request) {
        OutputConfig.Builder output = OutputConfig.builder().format(JsonOutputFormat.builder().schema(schema(request.schemaJson())).build());
        switch (request.effort()) {
            case LOW -> output.effort(OutputConfig.Effort.LOW);
            case MEDIUM -> output.effort(OutputConfig.Effort.MEDIUM);
            case HIGH -> output.effort(OutputConfig.Effort.HIGH);
            case NONE -> { }
        }
        MessageCreateParams.Builder b = MessageCreateParams.builder()
                .model(request.model())
                .maxTokens(request.maxTokens())
                .outputConfig(output.build())
                .addUserMessage(request.userText());
        if (!request.systemPrefix().isEmpty()) {
            // docs/architecture.md §5.6.2: the static prefix is the cacheable part; the breakpoint sits at its end.
            // One hour, because a round played by people takes longer than the default five minutes.
            b.systemOfTextBlockParams(List.of(TextBlockParam.builder()
                    .text(request.systemPrefix())
                    .cacheControl(CacheControlEphemeral.builder().ttl(CacheControlEphemeral.Ttl.TTL_1H).build())
                    .build()));
        }
        if (request.adaptiveThinking()) {
            b.thinking(ThinkingConfigAdaptive.builder().build());
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    private static JsonOutputFormat.Schema schema(String schemaJson) {
        Map<String, Object> tree = Json.read(schemaJson, Map.class);
        Map<String, JsonValue> fields = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : tree.entrySet()) {
            if (e.getKey().equals("$schema")) {
                continue; // the API takes the schema body, not the meta-schema declaration
            }
            fields.put(e.getKey(), JsonValue.from(e.getValue()));
        }
        return JsonOutputFormat.Schema.builder().putAllAdditionalProperties(fields).build();
    }

    @Override
    public void close() {
        client.close();
    }
}
