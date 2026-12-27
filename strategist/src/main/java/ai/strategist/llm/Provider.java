package ai.strategist.llm;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Whose models can think for a seat. {@code SC_STRATEGIST_MODE} names one by its {@link #id()} and
 * its key is read from {@link #keyVariable()}. Another service that speaks OpenAI's Chat
 * Completions API needs only a constant here, its prices in {@code Metrics} and its id in the
 * chart's schema.
 */
public enum Provider {

    ANTHROPIC("Claude", "claude-opus-5-6", "claude-haiku-5-5") {
        @Override
        LlmTransport connect(String apiKey) {
            return AnthropicTransport.withApiKey(apiKey);
        }
    },
    OPENAI("OpenAI", "gpt-6.2-sol", "gpt-6-luna") {
        @Override
        LlmTransport connect(String apiKey) {
            return new OpenAiTransport("https://api.openai.com/v1", apiKey, true);
        }
    },
    /** Google's OpenAI-compatible endpoint. It refuses fields it does not know, OpenAI's cache options among them. */
    GEMINI("Gemini", "gemini-4-carbon", "gemini-3.5-flash-lite") {
        @Override
        LlmTransport connect(String apiKey) {
            return new OpenAiTransport("https://generativelanguage.googleapis.com/v1beta/openai", apiKey, false);
        }
    };

    private final String title;
    private final String defaultModel;
    private final String chatModel;

    Provider(String title, String defaultModel, String chatModel) {
        this.title = title;
        this.defaultModel = defaultModel;
        this.chatModel = chatModel;
    }

    abstract LlmTransport connect(String apiKey);

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The name people know it by. */
    public String title() {
        return title;
    }

    public String defaultModel() {
        return defaultModel;
    }

    /** The small, cheap model that talks in the game's chat. */
    public String chatModel() {
        return chatModel;
    }

    public String keyVariable() {
        return name() + "_API_KEY";
    }

    public static Optional<Provider> named(String id) {
        return Arrays.stream(values()).filter(p -> p.id().equals(id)).findFirst();
    }

    /** The strategist on this provider, with the key and the model policy from the environment. */
    public LlmStrategist strategist(Map<String, String> env) {
        String key = env.get(keyVariable());
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("SC_STRATEGIST_MODE=" + id() + " needs " + keyVariable());
        }
        return new LlmStrategist(title, connect(key.trim()), ModelPolicy.fromEnv(defaultModel, chatModel, env));
    }
}
