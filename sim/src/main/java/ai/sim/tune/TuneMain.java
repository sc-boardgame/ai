package ai.sim.tune;

import ai.brain.eval.Weights;
import ai.sim.Arena;
import ai.tactician.TacticalBot;

/** Usage: {@code tune [iterations] [gamesPerIteration] [--seed S]}; prints the tuned weights as JSON. */
public final class TuneMain {

    private TuneMain() {
    }

    public static void main(String[] args) {
        int iterations = 8;
        int games = 16;
        long seed = 31_000;
        int positional = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--seed")) {
                seed = Long.parseLong(args[++i]);
            } else if (positional++ == 0) {
                iterations = Integer.parseInt(args[i]);
            } else {
                games = Integer.parseInt(args[i]);
            }
        }
        Tuner tuner = new Tuner(new Arena(), new TacticalBot.Budget(4, 160, 4, 3, 3, 2), games, 0.56);
        Weights tuned = tuner.tune(Weights.bundled(), iterations, seed, p -> System.err.printf(
                "iteration %d: weight %d × %.2f -> %.0f%% %s%n", p.iteration(), p.weightIndex(), p.factor(),
                p.winRate() * 100, p.accepted() ? "ACCEPTED" : "rejected"));
        System.out.println(tuned.toJson());
    }
}
