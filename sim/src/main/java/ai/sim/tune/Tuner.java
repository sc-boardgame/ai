package ai.sim.tune;

import ai.brain.eval.Evaluator;
import ai.brain.eval.Weights;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Bot;
import ai.playbook.PlaybookOrderPlanner;
import ai.sim.Arena;
import ai.sim.Ladder;
import ai.tactician.TacticalBot;
import engine.catalog.Catalog;
import engine.state.PlayerId;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * The evaluator tuning loop of docs/architecture.md §5.7/§8 (A2.6): coordinate hill-climbing over
 * the {@link Weights} vector. Each iteration perturbs one weight by a random factor in
 * {@code [0.6, 1.4]}, plays the candidate against the incumbent with tactical bots over
 * {@code gamesPerIteration} seeds, and adopts the candidate when it wins more than
 * {@code acceptAbove} of the decided games. Deterministic given the seed.
 */
public final class Tuner {

    public record Progress(int iteration, int weightIndex, double factor, double winRate, boolean accepted, Weights incumbent) {
    }

    private final Arena arena;
    private final TacticalBot.Budget budget;
    private final int gamesPerIteration;
    private final double acceptAbove;

    public Tuner(Arena arena, TacticalBot.Budget budget, int gamesPerIteration, double acceptAbove) {
        this.arena = arena;
        this.budget = budget;
        this.gamesPerIteration = gamesPerIteration;
        this.acceptAbove = acceptAbove;
    }

    public Weights tune(Weights start, int iterations, long seed, Consumer<Progress> progress) {
        SplittableRandom rnd = new SplittableRandom(seed);
        Weights incumbent = start;
        double[] vector = start.toArray();
        for (int i = 0; i < iterations; i++) {
            int index = rnd.nextInt(vector.length);
            double factor = 0.6 + rnd.nextDouble() * 0.8;
            double[] candidate = vector.clone();
            candidate[index] = candidate[index] * factor;
            Weights challenger = Weights.fromArray(candidate);
            Ladder.Result r = new Ladder(arena).run(factory("challenger", challenger), factory("incumbent", incumbent),
                    gamesPerIteration, seed + i * 1000L, false, 2);
            boolean accepted = r.winRateA() > acceptAbove && r.winsA() + r.winsB() >= gamesPerIteration / 2;
            if (accepted) {
                incumbent = challenger;
                vector = candidate;
            }
            progress.accept(new Progress(i, index, factor, r.winRateA(), accepted, incumbent));
        }
        return incumbent;
    }

    private Arena.BotFactory factory(String name, Weights weights) {
        return new Arena.BotFactory() {
            @Override
            public Bot create(PlayerId seat, Catalog catalog, long gameSeed) {
                return new TacticalBot(seat, catalog, PolicyProfile.DEFAULT, gameSeed, new PlaybookOrderPlanner(), budget,
                        new Evaluator(weights));
            }

            @Override
            public String name() {
                return name;
            }
        };
    }
}
