package ai.strategist.app;

import ai.strategist.BudgetedStrategist;
import ai.strategist.NullStrategist;
import ai.strategist.PlanRequest;
import ai.strategist.RecordedStrategist;
import ai.strategist.RecordingStrategist;
import ai.strategist.Strategist;
import ai.strategist.TokenMeter;
import ai.strategist.claude.ClaudeStrategist;
import ai.strategist.claude.ModelPolicy;
import ai.strategist.claude.SdkTransport;
import ai.strategist.context.ContextBuilder;
import ai.strategist.plan.Scheduler;
import engine.catalog.CatalogFixtures;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The strategist container's entry point (docs/architecture.md §7.2, §7.5). Environment:
 * <ul>
 *   <li>{@code SC_STRATEGIST_MODE} — {@code claude} (default) | {@code recorded} | {@code null}</li>
 *   <li>{@code ANTHROPIC_API_KEY} — the provider credential ({@code claude} mode; the SDK reads it)</li>
 *   <li>{@code SC_MODEL_DEEP}, {@code SC_MODEL_DRAFT}, {@code SC_MODEL_STANCE}, {@code SC_MODEL_REFLECTION} — model id overrides</li>
 *   <li>{@code SC_TOKEN_CAP} — tokens per game before the seat is downgraded to no plans (default 400000; 0 = none)</li>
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
        TokenMeter meter = new TokenMeter(Long.parseLong(env.getOrDefault("SC_TOKEN_CAP", "400000")));
        Strategist strategist = strategist(env, meter);
        ContextBuilder context = new ContextBuilder(CatalogFixtures.m1Stub());
        Scheduler scheduler = new Scheduler(strategist, report -> new PlanRequest(report, context.prompt(report)));
        StrategistServer server = new StrategistServer(scheduler, new Metrics(scheduler, meter), port);
        server.start();
        System.out.println("ai-strategist: mode=" + env.getOrDefault("SC_STRATEGIST_MODE", "claude") + " adapter=" + strategist.name()
                + " port=" + server.port() + " cap=" + meter.cap());
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        Thread.currentThread().join();
    }

    static Strategist strategist(Map<String, String> env, TokenMeter meter) throws IOException {
        String mode = env.getOrDefault("SC_STRATEGIST_MODE", "claude").toLowerCase();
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
            case "claude" -> new ClaudeStrategist(SdkTransport.fromEnv(), ModelPolicy.fromEnv(env));
            default -> throw new IllegalArgumentException("unknown SC_STRATEGIST_MODE " + mode);
        };
        Strategist budgeted = new BudgetedStrategist(base, meter);
        if (recording != null && !mode.equals("recorded")) {
            return new RecordingStrategist(budgeted, new FileWriter(recording, StandardCharsets.UTF_8, true));
        }
        return budgeted;
    }
}
