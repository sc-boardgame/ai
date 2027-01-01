package ai.strategist.app;

import ai.api.Json;
import ai.api.Notebook;
import ai.strategist.BudgetedStrategist;
import ai.strategist.NullStrategist;
import ai.strategist.PlanRequest;
import ai.strategist.RecordedStrategist;
import ai.strategist.RecordingStrategist;
import ai.strategist.Strategist;
import ai.strategist.TokenMeter;
import ai.strategist.llm.Provider;
import ai.strategist.context.ContextBuilder;
import ai.strategist.context.TalkPrompt;
import ai.strategist.plan.Scheduler;
import engine.catalog.Catalog;
import engine.catalog.CatalogFixtures;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The strategist container's entry point (docs/architecture.md §7.2, §7.5). Environment:
 * <ul>
 *   <li>{@code SC_STRATEGIST_MODE} — a {@link Provider}: {@code anthropic} (default), {@code openai}, {@code gemini} | {@code recorded} | {@code null}</li>
 *   <li>{@code ANTHROPIC_API_KEY}, {@code OPENAI_API_KEY}, {@code GEMINI_API_KEY} — the credential of the provider named</li>
 *   <li>{@code SC_MODEL_DEEP}, {@code SC_MODEL_REPAIR} — model id overrides</li>
 *   <li>{@code SC_TOKEN_CAP} — tokens per game before the seat is downgraded to no plans (default 400000; 0 = none)</li>
 *   <li>{@code SC_TOKENS_USED} — how many of them the game used before this container started (default 0)</li>
 *   <li>{@code SC_NOTEBOOK} — a file with the notes from earlier games ({@link Notebook} as JSON) this seat plays by (default: none)</li>
 *   <li>{@code SC_STRATEGIST_PORT} — the API port (default 8090)</li>
 *   <li>{@code SC_RECORDING} — a JSON-lines file: read in {@code recorded} mode, appended to in the other modes</li>
 * </ul>
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> env = System.getenv();
        int port = Integer.parseInt(env.getOrDefault("SC_STRATEGIST_PORT", "8090"));
        TokenMeter meter = new TokenMeter(Long.parseLong(env.getOrDefault("SC_TOKEN_CAP", "400000")),
                Long.parseLong(env.getOrDefault("SC_TOKENS_USED", "0")));
        Strategist strategist = strategist(env, meter);
        Catalog catalog = CatalogFixtures.m1Stub();
        ContextBuilder context = new ContextBuilder(catalog, notebook(env));
        Scheduler scheduler = new Scheduler(strategist, report -> new PlanRequest(report, context.prompt(report)));
        StrategistServer server = new StrategistServer(scheduler,
                t -> strategist.talk(t, TalkPrompt.of(t, catalog)).answer(), new Metrics(scheduler, meter), meter::spent, port);
        server.start();
        System.out.println("ai-strategist: mode=" + env.getOrDefault("SC_STRATEGIST_MODE", "anthropic") + " adapter=" + strategist.name()
                + " port=" + server.port() + " cap=" + meter.cap());
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        Thread.currentThread().join();
    }

    /** An unreadable notebook is no reason not to play. */
    static Notebook notebook(Map<String, String> env) {
        String file = env.get("SC_NOTEBOOK");
        if (file == null || file.isBlank()) {
            return Notebook.EMPTY;
        }
        try {
            Notebook notebook = Json.read(Files.readString(Path.of(file)), Notebook.class);
            System.out.println("ai-strategist: " + notebook.notes().size() + " notes from earlier games");
            return notebook;
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("ai-strategist: the notes from earlier games cannot be read: " + e);
            return Notebook.EMPTY;
        }
    }

    static Strategist strategist(Map<String, String> env, TokenMeter meter) throws IOException {
        String mode = env.getOrDefault("SC_STRATEGIST_MODE", "anthropic").toLowerCase();
        String recording = env.get("SC_RECORDING");
        Strategist base = switch (mode) {
            case "null" -> NullStrategist.INSTANCE;
            case "recorded" -> {
                if (recording == null) {
                    throw new IllegalArgumentException("SC_STRATEGIST_MODE=recorded needs SC_RECORDING");
                }
                try (FileReader in = new FileReader(recording, StandardCharsets.UTF_8)) {
                    yield RecordedStrategist.read(in);
                }
            }
            default -> Provider.named(mode)
                    .orElseThrow(() -> new IllegalArgumentException("unknown SC_STRATEGIST_MODE " + mode))
                    .strategist(env);
        };
        Strategist budgeted = new BudgetedStrategist(base, meter);
        if (recording != null && !mode.equals("recorded")) {
            return new RecordingStrategist(budgeted, new FileWriter(recording, StandardCharsets.UTF_8, true));
        }
        return budgeted;
    }
}
