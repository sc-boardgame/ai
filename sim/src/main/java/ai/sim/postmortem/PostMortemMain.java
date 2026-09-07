package ai.sim.postmortem;

import ai.sim.Arena;
import ai.sim.ArenaMain;
import ai.sim.position.Position;
import engine.state.PlayerId;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Command line of the post-mortem (run from the {@code sim} distribution's classpath, like the
 * other offline tasks):
 * <pre>
 * postmortem arena [games] [a] [b] [--bw] [--seed S] [--players N] [--seat player1] [--budget quick|standard]
 *                  [--clusters all|NAME,NAME] [--samples N] [--max-decisions N] [--top K] [--out DIR]
 * postmortem replay --server-journal FILE --bot-journal FILE --seat player2 [--budget …] [--clusters …] [--top K] [--out DIR]
 * </pre>
 * {@code a}/{@code b} are {@link ArenaMain}'s bot specs. The report goes to standard output and, with
 * {@code --out}, to {@code DIR/report.md}; the worst arena decisions go to {@code DIR/positions/}.
 */
public final class PostMortemMain {

    private PostMortemMain() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0 || !(args[0].equals("arena") || args[0].equals("replay"))) {
            System.err.println("usage: postmortem arena|replay …  (see the class comment)");
            System.exit(2);
        }
        boolean replay = args[0].equals("replay");
        int games = 4;
        String a = "tactical";
        String b = "reflex";
        boolean broodWar = false;
        long seed = 1000;
        int players = 2;
        Optional<PlayerId> seat = Optional.empty();
        Counterfactual.Budget budget = Counterfactual.Budget.QUICK;
        String clusters = "all";
        int samples = -1;
        int maxDecisions = -1;
        int top = 20;
        Optional<Path> out = Optional.empty();
        Path serverJournal = null;
        Path botJournal = null;
        int positional = 0;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--bw" -> broodWar = true;
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--players" -> players = Integer.parseInt(args[++i]);
                case "--seat" -> seat = Optional.of(new PlayerId(args[++i]));
                case "--budget" -> budget = args[++i].equalsIgnoreCase("standard") ? Counterfactual.Budget.STANDARD : Counterfactual.Budget.QUICK;
                case "--clusters" -> clusters = args[++i];
                case "--samples" -> samples = Integer.parseInt(args[++i]);
                case "--max-decisions" -> maxDecisions = Integer.parseInt(args[++i]);
                case "--top" -> top = Integer.parseInt(args[++i]);
                case "--out" -> out = Optional.of(Path.of(args[++i]));
                case "--server-journal" -> serverJournal = Path.of(args[++i]);
                case "--bot-journal" -> botJournal = Path.of(args[++i]);
                default -> {
                    switch (positional++) {
                        case 0 -> games = Integer.parseInt(args[i]);
                        case 1 -> a = args[i];
                        case 2 -> b = args[i];
                        default -> throw new IllegalArgumentException("unexpected argument " + args[i]);
                    }
                }
            }
        }
        budget = budget.withClusters(PostMortem.clusters(clusters));
        if (samples > 0) {
            budget = new Counterfactual.Budget(samples, budget.stepCap(), budget.maxCandidates(), budget.maxLegal(), budget.clusters(),
                    budget.maxDecisions());
        }
        if (maxDecisions >= 0) {
            budget = budget.withMaxDecisions(maxDecisions);
        }
        Arena arena = new Arena();
        PostMortem postMortem = new PostMortem(arena);
        List<PostMortem.Result> results = new ArrayList<>();
        if (replay) {
            if (serverJournal == null || botJournal == null || seat.isEmpty()) {
                System.err.println("replay needs --server-journal, --bot-journal and --seat");
                System.exit(2);
            }
            results.add(postMortem.replay(serverJournal, botJournal, seat.get(), budget));
        } else {
            Arena.BotFactory fa = ArenaMain.factory(a);
            Arena.BotFactory fb = ArenaMain.factory(b);
            for (int g = 0; g < games; g++) {
                long gameSeed = seed + g;
                boolean swap = g % 2 == 1;
                Arena.Config config = Arena.Config.of(players, gameSeed, broodWar);
                Optional<PlayerId> only = seat;
                if (only.isEmpty()) {
                    only = Optional.of(new PlayerId(swap ? "player2" : "player1")); // the seat a plays
                }
                final boolean swapped = swap;
                results.add(postMortem.arena(config, s -> s.leader().equals("player1") == !swapped ? fa : fb, budget, only));
                System.err.println(String.format(Locale.ROOT, "game %d/%d rated: %d verdicts", g + 1, games,
                        results.get(results.size() - 1).verdicts().size()));
            }
        }
        String report = PostMortem.report(results, top);
        System.out.print(report);
        if (out.isPresent()) {
            Files.createDirectories(out.get().resolve("positions"));
            Files.writeString(out.get().resolve("report.md"), report, StandardCharsets.UTF_8);
            int n = 0;
            for (Position p : PostMortem.positions(results, top, a.startsWith("tactical") || a.equals("hard") || a.equals("commander")
                    ? "tactical" : "reflex")) {
                Files.writeString(out.get().resolve("positions").resolve(String.format(Locale.ROOT, "post-mortem-%02d.json", ++n)),
                        p.toJson(), StandardCharsets.UTF_8);
            }
        }
    }
}
