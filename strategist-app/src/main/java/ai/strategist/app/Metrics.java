package ai.strategist.app;

import ai.api.Usage;
import ai.strategist.TokenMeter;
import ai.strategist.plan.Scheduler;
import java.util.Locale;
import java.util.Map;

/**
 * {@code GET /metrics} in Prometheus text format (docs/architecture.md §7.4): strategist calls by
 * outcome, cumulative latency, tokens by class and an estimated cost in USD from the first-party
 * list prices per model (input / output per MTok; cache reads at a tenth of input, cache writes at
 * a quarter over).
 */
public final class Metrics {

    /** Prices per million tokens: input, output, cache read. Models not listed cost as the default one. */
    static final Map<String, double[]> PRICES = Map.ofEntries(
            entry("claude-opus-5-6", 4.0, 20.0, 0.2),
            entry("claude-opus-5", 5.0, 25.0, 0.5),
            entry("claude-sonnet-5-6", 2.0, 10.0, 0.1),
            entry("claude-sonnet-5", 2.0, 10.0, 0.2),
            entry("claude-haiku-5-5", 0.1, 0.5, 0.01),
            entry("claude-haiku-4-5", 1.0, 5.0, 0.1),
            entry("gpt-6.3-astra", 8.0, 40.0, 0.4),
            entry("gpt-6.2-sol", 2.0, 10.0, 0.1),
            entry("gpt-6-luna", 0.1, 0.5, 0.01),
            entry("gemini-4-carbon", 4.0, 20.0, 0.2),
            entry("gemini-4-hydrogen", 1.5, 7.5, 0.075),
            entry("gemini-3.5-flash-lite", 0.3, 2.5, 0.03));

    private static Map.Entry<String, double[]> entry(String model, double input, double output, double cacheRead) {
        return Map.entry(model, new double[] {input, output, cacheRead});
    }

    private final Scheduler scheduler;
    private final TokenMeter meter;

    public Metrics(Scheduler scheduler, TokenMeter meter) {
        this.scheduler = scheduler;
        this.meter = meter;
    }

    public static double costUsd(Usage u) {
        double[] p = PRICES.getOrDefault(u.model(), PRICES.get("claude-opus-5-6"));
        return (u.inputTokens() * p[0] + u.cacheReadTokens() * p[2] + u.cacheCreationTokens() * p[0] * 1.25
                + u.outputTokens() * p[1]) / 1_000_000.0;
    }

    public String render() {
        Scheduler.Stats s = scheduler.stats();
        Usage total = meter.total();
        StringBuilder out = new StringBuilder();
        counter(out, "sc_strategist_situations_total", "Situations posted", s.submitted());
        counter(out, "sc_strategist_duplicates_total", "Situations already known", s.duplicates());
        counter(out, "sc_strategist_rejected_total", "Situations rejected by the round budget", s.rejected());
        counter(out, "sc_strategist_cancelled_total", "Calls cancelled (superseded, pre-empted, invalidated)", s.cancelled());
        counter(out, "sc_strategist_plans_total", "Plans published", s.planned());
        counter(out, "sc_strategist_no_plan_total", "Calls that ended without a plan", s.noPlan());
        for (Map.Entry<String, Long> e : s.noPlanReasons().entrySet()) {
            out.append("sc_strategist_no_plan_reason_total{reason=\"").append(e.getKey().replace('"', '\'')).append("\"} ")
                    .append(e.getValue()).append('\n');
        }
        counter(out, "sc_strategist_latency_ms_total", "Cumulative call latency in milliseconds", s.latencyMsTotal());
        out.append("# HELP sc_strategist_tokens_total Tokens metered by class\n# TYPE sc_strategist_tokens_total counter\n");
        out.append("sc_strategist_tokens_total{class=\"input\"} ").append(total.inputTokens()).append('\n');
        out.append("sc_strategist_tokens_total{class=\"cache_read\"} ").append(total.cacheReadTokens()).append('\n');
        out.append("sc_strategist_tokens_total{class=\"cache_creation\"} ").append(total.cacheCreationTokens()).append('\n');
        out.append("sc_strategist_tokens_total{class=\"output\"} ").append(total.outputTokens()).append('\n');
        out.append("# HELP sc_strategist_cost_usd Estimated spend at list prices\n# TYPE sc_strategist_cost_usd gauge\n");
        double cost = meter.byModel().values().stream().mapToDouble(Metrics::costUsd).sum();
        out.append("sc_strategist_cost_usd ").append(String.format(Locale.ROOT, "%.6f", cost)).append('\n');
        out.append("# HELP sc_strategist_token_cap Per-game token cap (0 = none)\n# TYPE sc_strategist_token_cap gauge\n");
        out.append("sc_strategist_token_cap ").append(meter.cap()).append('\n');
        return out.toString();
    }

    private static void counter(StringBuilder out, String name, String help, long value) {
        out.append("# HELP ").append(name).append(' ').append(help).append("\n# TYPE ").append(name).append(" counter\n")
                .append(name).append(' ').append(value).append('\n');
    }
}
