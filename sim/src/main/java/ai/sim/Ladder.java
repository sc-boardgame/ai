package ai.sim;

import engine.state.PlayerId;
import engine.state.Variant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * A series of games between two bot factories over consecutive seeds, alternating which factory
 * takes seat one, with the aggregate the milestones are accepted on (docs/architecture.md §8): win
 * rate over finished games, plus rejection and stall counts.
 */
public final class Ladder {

    public record Result(String a, String b, int games, int finished, int stalled, int engineErrors, int stepCapped,
                         int winsA, int winsB, int shared, int rejections, double avgCommands, double avgRounds,
                         double avgMillis, List<GameRecord> records) {

        public double winRateA() {
            int decided = winsA + winsB;
            return decided == 0 ? 0.5 : (double) winsA / decided;
        }

        public String summary() {
            return String.format(
                    "%s vs %s: games=%d finished=%d stalled=%d engineErrors=%d capped=%d | wins %s=%d %s=%d shared=%d (%.0f%% for %s)"
                            + " | rejections=%d | avg commands=%.0f rounds=%.1f ms=%.0f",
                    a, b, games, finished, stalled, engineErrors, stepCapped, a, winsA, b, winsB, shared, winRateA() * 100, a,
                    rejections, avgCommands, avgRounds, avgMillis);
        }
    }

    private final Arena arena;

    public Ladder(Arena arena) {
        this.arena = arena;
    }

    public Result run(Arena.BotFactory a, Arena.BotFactory b, int games, long firstSeed, boolean broodWar, int players,
                      Variant... options) {
        return run(a, b, games, firstSeed, broodWar, players, true, options);
    }

    public Result run(Arena.BotFactory a, Arena.BotFactory b, int games, long firstSeed, boolean broodWar,
                      int players, boolean parallel, Variant... options) {
        IntStream seeds = IntStream.range(0, games);
        List<GameRecord> records = (parallel ? seeds.parallel() : seeds)
                .mapToObj(i -> playOne(a, b, firstSeed + i, i, broodWar, players, options))
                .toList();
        int finished = 0, stalled = 0, errors = 0, capped = 0, winsA = 0, winsB = 0, shared = 0, rejections = 0;
        double commands = 0, rounds = 0, millis = 0;
        for (int i = 0; i < records.size(); i++) {
            GameRecord r = records.get(i);
            rejections += r.rejections().size();
            commands += r.commands();
            rounds += r.rounds();
            millis += r.wallNanos() / 1e6;
            switch (r.outcome()) {
                case FINISHED -> finished++;
                case STALLED -> stalled++;
                case ENGINE_ERROR -> errors++;
                case STEP_CAP -> capped++;
            }
            if (!r.finished()) {
                continue;
            }
            boolean aWon = r.winners().stream().anyMatch(w -> r.botNames().get(w).equals(a.name()));
            boolean bWon = r.winners().stream().anyMatch(w -> r.botNames().get(w).equals(b.name()));
            if (aWon && bWon) {
                shared++;
            } else if (aWon) {
                winsA++;
            } else if (bWon) {
                winsB++;
            }
        }
        int n = Math.max(1, records.size());
        return new Result(a.name(), b.name(), records.size(), finished, stalled, errors, capped, winsA, winsB, shared,
                rejections, commands / n, rounds / n, millis / n, records);
    }

    private GameRecord playOne(Arena.BotFactory a, Arena.BotFactory b, long seed, int index, boolean broodWar, int players,
                               Variant... options) {
        Arena.Config config = Arena.Config.of(players, seed, broodWar).with(options);
        // Alternate which factory sits first; remaining seats alternate too.
        Map<PlayerId, Arena.BotFactory> assignment = new LinkedHashMap<>();
        List<PlayerId> seats = new ArrayList<>(config.seats());
        for (int i = 0; i < seats.size(); i++) {
            boolean aSeat = (i + index) % 2 == 0;
            assignment.put(seats.get(i), aSeat ? a : b);
        }
        return arena.play(config, assignment::get);
    }
}
