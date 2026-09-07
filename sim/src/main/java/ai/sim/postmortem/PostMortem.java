package ai.sim.postmortem;

import ai.brain.router.Cluster;
import ai.sim.Arena;
import ai.sim.GameRecord;
import ai.sim.position.Position;
import engine.command.Command;
import engine.state.PlayerId;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * The offline learning loop's first half (docs/architecture.md §5.9, §8; the tuning and priors
 * producers are the second): take games — played here in the arena, or a real one from the
 * server's journal plus the bot's — rate every journaled decision with the truth
 * ({@link Counterfactual}), and aggregate the regrets per cluster and provider into a report a
 * developer can act on. High-regret decisions come out as {@link Position} files too, so a
 * finding becomes a regression test the moment someone has confirmed it
 * ({@code sim/src/test/resources/positions/}).
 *
 * <p>Nothing here changes a bot: the output is evidence, and a fix is a code or data change
 * verified in the ladder, which is the only way a non-learned layer can learn
 * (docs/fixing-bot-behaviour.md, docs/system.md §8).
 */
public final class PostMortem {

    /** The verdicts of one game and where they came from. */
    public record Result(String source, long seed, boolean broodWar, int decisionsSeen, List<Verdict> verdicts) {
        public Result {
            verdicts = List.copyOf(verdicts);
        }
    }

    private final Arena arena;

    public PostMortem(Arena arena) {
        this.arena = arena;
    }

    /** Plays one arena game and rates {@code seats}' decisions (all seats when empty). */
    public Result arena(Arena.Config config, Function<PlayerId, Arena.BotFactory> factories, Counterfactual.Budget budget,
                        Optional<PlayerId> onlySeat) {
        Counterfactual rater = new Counterfactual(arena.engine(), arena.catalog(), budget, config.seed());
        List<Verdict> verdicts = new ArrayList<>();
        int[] seen = {0};
        String source = "arena seed " + config.seed();
        GameRecord record = arena.play(config, factories, (round, state) -> { }, (seat, before, command) -> { },
                (seat, before, input, memory, decision) -> {
                    if (onlySeat.isPresent() && !onlySeat.get().equals(seat)) {
                        return;
                    }
                    if (budget.maxDecisions() > 0 && seen[0] >= budget.maxDecisions()) {
                        return;
                    }
                    if (!budget.clusters().contains(decision.cluster())) {
                        return;
                    }
                    seen[0]++;
                    rater.rate(source, config.seed(), before, seat, input, memory, decision).ifPresent(verdicts::add);
                });
        return new Result(source + " (" + record.outcome() + ")", config.seed(), config.ruleset().broodWar(), seen[0], verdicts);
    }

    /** Refolds a real game from its server journal and rates the decisions the bot's journal recorded for {@code seat}. */
    public Result replay(Path serverJournal, Path botJournal, PlayerId seat, Counterfactual.Budget budget) {
        JournalReplay.Game game = JournalReplay.loadServerJournal(serverJournal);
        List<JournalReplay.Line> lines = JournalReplay.loadBotJournal(botJournal);
        return replay(game, lines, seat, budget, serverJournal.getFileName().toString());
    }

    public Result replay(JournalReplay.Game game, List<JournalReplay.Line> lines, PlayerId seat, Counterfactual.Budget budget,
                         String source) {
        Counterfactual rater = new Counterfactual(arena.engine(), arena.catalog(), budget, game.seed());
        List<Verdict> verdicts = new ArrayList<>();
        int seen = 0;
        for (JournalReplay.Aligned a : JournalReplay.align(game, lines, seat, arena.engine())) {
            if (!budget.clusters().contains(a.decision().cluster())) {
                continue;
            }
            if (budget.maxDecisions() > 0 && seen >= budget.maxDecisions()) {
                break;
            }
            seen++;
            rater.rate(source, game.seed(), a.before(), a.seat(), a.input(), a.memory(), a.decision()).ifPresent(verdicts::add);
        }
        return new Result(source, game.seed(), game.ruleset().broodWar(), seen, verdicts);
    }

    /** Per cluster: how many decisions, how much regret, how often the best command was never on the bot's list. */
    public record Aggregate(String key, int decisions, double meanRegret, double maxRegret, int misranked, int misses) {
    }

    public static List<Aggregate> byCluster(List<Result> results) {
        return aggregate(results, v -> v.cluster().name());
    }

    public static List<Aggregate> byProvider(List<Result> results) {
        return aggregate(results, Verdict::provider);
    }

    private static List<Aggregate> aggregate(List<Result> results, Function<Verdict, String> key) {
        Map<String, List<Verdict>> groups = new TreeMap<>();
        for (Result r : results) {
            for (Verdict v : r.verdicts()) {
                groups.computeIfAbsent(key.apply(v), k -> new ArrayList<>()).add(v);
            }
        }
        List<Aggregate> out = new ArrayList<>();
        for (Map.Entry<String, List<Verdict>> e : groups.entrySet()) {
            double total = 0;
            double max = 0;
            int misranked = 0;
            int misses = 0;
            for (Verdict v : e.getValue()) {
                total += v.regret();
                max = Math.max(max, v.regret());
                misranked += v.misranked() ? 1 : 0;
                misses += v.bestWasCandidate() ? 0 : 1;
            }
            out.add(new Aggregate(e.getKey(), e.getValue().size(), total / e.getValue().size(), max, misranked, misses));
        }
        return out;
    }

    /** The verdicts of every result, highest regret first. */
    public static List<Verdict> worst(List<Result> results, int top) {
        List<Verdict> all = new ArrayList<>();
        results.forEach(r -> all.addAll(r.verdicts()));
        all.sort(Comparator.comparingDouble(Verdict::regret).reversed());
        return all.subList(0, Math.min(top, all.size()));
    }

    /** The Markdown report: what was rated, the aggregates, and the worst decisions with what would have been better. */
    public static String report(List<Result> results, int top) {
        StringBuilder out = new StringBuilder("# Post-mortem\n\n");
        int decisions = 0;
        int rated = 0;
        for (Result r : results) {
            decisions += r.decisionsSeen();
            rated += r.verdicts().size();
        }
        out.append(results.size()).append(" game(s), ").append(decisions).append(" decisions in rated clusters, ")
                .append(rated).append(" rated (the rest had one candidate or no completed playout).\n\n");
        for (Result r : results) {
            out.append("- ").append(r.source()).append(r.broodWar() ? " (Brood War)" : "").append(": ")
                    .append(r.verdicts().size()).append(" rated\n");
        }
        table(out, "By cluster", byCluster(results));
        table(out, "By provider", byProvider(results));
        out.append("\n## Worst decisions\n\n")
                .append("Regret is the evaluator's score of the best candidate at the end of the round minus the chosen one's, ")
                .append("averaged over the playouts. *miss* means the best command was never on the bot's candidate list ")
                .append("(a generator defect); *misranked* means it was, and lost (a scorer defect).\n\n")
                .append("| regret | game | seat | seq | round | cluster | provider | chosen | better | kind |\n|---|---|---|---|---|---|---|---|---|---|\n");
        for (Verdict v : worst(results, top)) {
            out.append(String.format(Locale.ROOT, "| %.2f | %s | %s | %d | %d | %s | %s | `%s` | `%s` | %s |%n",
                    v.regret(), v.source(), v.seat().leader(), v.seq(), v.round(), v.cluster(), v.provider(),
                    shortText(v.chosen()), shortText(v.best()), v.bestWasCandidate() ? (v.regret() > 0 ? "misranked" : "-") : "miss"));
        }
        return out.toString();
    }

    private static void table(StringBuilder out, String title, List<Aggregate> rows) {
        out.append("\n## ").append(title).append("\n\n| ").append(title.substring(3).toLowerCase(Locale.ROOT))
                .append(" | decisions | mean regret | max regret | misranked | misses |\n|---|---|---|---|---|---|\n");
        for (Aggregate a : rows) {
            out.append(String.format(Locale.ROOT, "| %s | %d | %.2f | %.2f | %d | %d |%n", a.key(), a.decisions(), a.meanRegret(),
                    a.maxRegret(), a.misranked(), a.misses()));
        }
    }

    /**
     * The worst arena verdicts as position files expecting the <em>better</em> command's kind (and,
     * for a placement, its order type and planet) — the "exported as a position test" of
     * docs/architecture.md §5.9. Only arena games export: a position replays from a seed. They are
     * suggestions for a developer to confirm, not tests yet; see docs/fixing-bot-behaviour.md §7.
     */
    public static List<Position> positions(List<Result> results, int top, String bot) {
        List<Position> out = new ArrayList<>();
        for (Verdict v : worst(results, top)) {
            if (!v.source().startsWith("arena")) {
                continue;
            }
            boolean broodWar = results.stream().filter(r -> r.source().equals(v.source())).findFirst().map(Result::broodWar).orElse(false);
            Optional<String> type = Optional.empty();
            Optional<String> planet = Optional.empty();
            if (v.best() instanceof Command.PlaceOrder p) {
                type = Optional.of(p.type().name());
                planet = Optional.of(p.planet().name());
            }
            String name = String.format(Locale.ROOT, "post-mortem seed %d seq %d: %s %s, regret %.2f", v.seed(), v.seq(),
                    v.seat().leader(), v.cluster(), v.regret());
            out.add(new Position(name, v.seed(), broodWar, "NONE", (int) v.seq(), v.seat().leader(), bot,
                    new Position.Expectation(v.best().getClass().getSimpleName(), type, planet, Optional.empty(), Optional.empty())));
        }
        return out;
    }

    /** A command as a table cell: the seat is its own column, ids read as their names, 80 characters at most. */
    static String shortText(Command c) {
        String s = c.toString()
                .replaceAll("player=PlayerId\\[leader=[^\\]]+\\], ?", "")
                .replaceAll("PlayerId\\[leader=([^\\]]+)\\]", "$1")
                .replaceAll("PlanetId\\[name=([^\\]]+)\\]", "$1")
                .replaceAll("OrderId\\[owner=([^,]+), type=([A-Z]+), special=(true|false), index=(\\d+)\\]", "$1's $2#$4")
                .replaceAll("Optional\\.empty", "-")
                .replace("|", "\\|");
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    /** A cluster filter from the command line: comma-separated cluster names, or {@code all}. */
    static java.util.Set<Cluster> clusters(String spec) {
        if (spec.equalsIgnoreCase("all")) {
            return Counterfactual.Budget.RATED;
        }
        java.util.Set<Cluster> out = new java.util.LinkedHashSet<>();
        for (String s : spec.split(",")) {
            out.add(Cluster.valueOf(s.trim().toUpperCase(Locale.ROOT)));
        }
        return out;
    }
}
