package ai.strategist.llm;

import ai.api.Json;
import ai.api.Usage;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.core.RequestOptions;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.ReasoningEffort;
import com.openai.models.ResponseFormatJsonSchema;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionContentPartText;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.completions.CompletionUsage;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link LlmTransport} on the official OpenAI Java SDK. It uses the Chat Completions API rather
 * than the newer Responses API because other providers offer that one too ({@link Provider}).
 */
public final class OpenAiTransport implements LlmTransport {

    private final OpenAIClient client;
    private final String apiKey;
    private final boolean cacheBreakpoints;

    /** {@code cacheBreakpoints}: whether the service takes OpenAI's {@code prompt_cache_options}. */
    public OpenAiTransport(String baseUrl, String apiKey, boolean cacheBreakpoints) {
        this.client = OpenAIOkHttpClient.builder().baseUrl(baseUrl).apiKey(apiKey).build();
        this.apiKey = apiKey;
        this.cacheBreakpoints = cacheBreakpoints;
    }

    @Override
    public LlmResult send(LlmRequest request) throws ProviderException {
        ChatCompletion answer;
        try {
            answer = client.chat().completions().create(params(request, cacheBreakpoints),
                    RequestOptions.builder().timeout(request.timeout()).build());
        } catch (OpenAIServiceException e) {
            throw new ProviderException(withoutKey(said(e)), e.statusCode(), e);
        } catch (OpenAIIoException e) {
            throw new ProviderException("connection: " + withoutKey(String.valueOf(e.getMessage())), 0, e);
        } catch (RuntimeException e) {
            throw new ProviderException(e.getClass().getSimpleName() + ": " + withoutKey(String.valueOf(e.getMessage())), 0, e);
        }
        Usage usage = answer.usage().map(u -> usage(request.model(), u)).orElse(Usage.NONE);
        String id = answer.id().orElse("");
        Optional<ChatCompletion.Choice> choice = answer.choices().flatMap(all -> all.stream().findFirst());
        Optional<ChatCompletionMessage> message = choice.flatMap(ChatCompletion.Choice::message);
        if (message.isEmpty()) {
            return new LlmResult("no answer", "", usage, id);
        }
        if (message.get().refusal().filter(r -> !r.isEmpty()).isPresent()) {
            return new LlmResult(LlmResult.REFUSAL, "", usage, id);
        }
        String finished = choice.get().finishReason().map(ChatCompletion.Choice.FinishReason::asString).orElse("stop");
        String stop = switch (finished) {
            case "stop" -> LlmResult.DONE;
            case "length" -> LlmResult.CUT;
            case "content_filter" -> LlmResult.REFUSAL;
            default -> finished;
        };
        return new LlmResult(stop, message.get().content().orElse(""), usage, id);
    }

    /** {@code prompt_tokens} counts everything that was sent, so what the cache read or wrote is taken out of it. */
    private static Usage usage(String model, CompletionUsage u) {
        Optional<CompletionUsage.PromptTokensDetails> details = u.promptTokensDetails();
        long read = details.flatMap(CompletionUsage.PromptTokensDetails::cachedTokens).orElse(0L);
        long written = details.flatMap(CompletionUsage.PromptTokensDetails::cacheWriteTokens).orElse(0L);
        long sent = u.promptTokens().orElse(0L);
        // Thinking that a service leaves out of completion_tokens is still in the total, and paid for.
        long output = Math.max(u.completionTokens().orElse(0L), u.totalTokens().orElse(0L) - sent);
        return new Usage(model, Math.max(0, sent - read - written), read, written, output);
    }

    /** What the API gives as the reason, such as a key it does not know or an account without credit. */
    private static String said(OpenAIServiceException e) {
        Object body = e.body().convert(Object.class);
        // Google wraps the error in a list.
        if (body instanceof List<?> list && !list.isEmpty()) {
            body = list.getFirst();
        }
        if (body instanceof Map<?, ?> map) {
            Object error = map.containsKey("error") ? map.get("error") : map;
            if (error instanceof Map<?, ?> fields && fields.get("message") instanceof String message) {
                return message;
            }
        }
        return String.valueOf(e.getMessage());
    }

    /** OpenAI quotes a wrong key with its middle starred out. */
    private String withoutKey(String message) {
        return message.replace(apiKey, "***").replaceAll("sk-[^\\s.,]+", "***");
    }

    /** The request as the SDK sends it; separated so it can be checked without a network. */
    static ChatCompletionCreateParams params(LlmRequest request, boolean cacheBreakpoints) {
        ChatCompletionCreateParams.Builder b = ChatCompletionCreateParams.builder()
                .model(request.model())
                .maxCompletionTokens(request.maxTokens())
                .responseFormat(ResponseFormatJsonSchema.builder()
                        .jsonSchema(ResponseFormatJsonSchema.JsonSchema.builder()
                                .name("answer")
                                .strict(true)
                                .schema(schema(request.schemaJson()))
                                .build())
                        .build());
        if (!request.systemPrefix().isEmpty()) {
            if (cacheBreakpoints) {
                // As for Claude, only the prefix is worth caching: what follows it is new every time.
                b.promptCacheOptions(ChatCompletionCreateParams.PromptCacheOptions.builder()
                        .mode(ChatCompletionCreateParams.PromptCacheOptions.Mode.EXPLICIT).build());
                b.addSystemMessageOfArrayOfContentParts(List.of(ChatCompletionContentPartText.builder()
                        .text(request.systemPrefix())
                        .promptCacheBreakpoint(ChatCompletionContentPartText.PromptCacheBreakpoint.builder().build())
                        .build()));
            } else {
                b.addSystemMessage(request.systemPrefix());
            }
        }
        b.addUserMessage(request.userText());
        switch (request.effort()) {
            case LOW -> b.reasoningEffort(ReasoningEffort.LOW);
            case MEDIUM -> b.reasoningEffort(ReasoningEffort.MEDIUM);
            case HIGH -> b.reasoningEffort(ReasoningEffort.HIGH);
            case NONE -> { }
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    private static ResponseFormatJsonSchema.JsonSchema.Schema schema(String schemaJson) {
        Map<String, Object> tree = Json.read(schemaJson, Map.class);
        ResponseFormatJsonSchema.JsonSchema.Schema.Builder b = ResponseFormatJsonSchema.JsonSchema.Schema.builder();
        tree.forEach((name, value) -> {
            if (!name.equals("$schema")) {
                b.putAdditionalProperty(name, JsonValue.from(value));
            }
        });
        return b.build();
    }

    @Override
    public void close() {
        client.close();
    }
}
