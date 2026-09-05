package ai.tactician;

import ai.brain.plan.OrderPlanner;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Bot;
import ai.brain.seat.Candidate;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.Engine;
import engine.ReduceResult;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.event.Event;
import engine.state.GameState;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Flat Monte Carlo over determinizations for a set of concrete candidate commands
 * (docs/architecture.md §5.4): for each of {@code samples} determinizations of the view, every
 * candidate is applied and the game played out with reflex bots to the horizon, then scored for
 * the seat by the evaluator. Returns every candidate with its aggregated score (mean, or the lower
 * quartile for a defensive temperament); samples in which a candidate was refused or the playout
 * did not complete are discarded for that candidate. Deterministic given the seed.
 */
public final class Search {

    private final Engine engine;
    private final Catalog catalog;
    private final Rollout rollout;
    private final PlayerId seat;
    private final PolicyProfile profile;
    private final long gameSeed;
    private final OrderPlanner planner;
    private final Bot self;

    public Search(Engine engine, Catalog catalog, Rollout rollout, PlayerId seat, PolicyProfile profile, long gameSeed,
                  OrderPlanner planner, Bot self) {
        this.engine = engine;
        this.catalog = catalog;
        this.rollout = rollout;
        this.seat = seat;
        this.profile = profile;
        this.gameSeed = gameSeed;
        this.planner = planner;
        this.self = self;
    }

    public List<Candidate> evaluate(SeatInput input, SeatMemory memory, List<Command> candidates,
                                    Rollout.Horizon horizon, int samples, int stepCap) {
        Map<Command, double[]> scores = new HashMap<>();
        for (Command c : candidates) {
            double[] acc = new double[samples];
            Arrays.fill(acc, Double.NaN);
            scores.put(c, acc);
        }
        for (int i = 0; i < samples; i++) {
            long sampleSeed = gameSeed ^ ((input.seq() * 131 + i) * 0x9E3779B97F4A7C15L);
            GameState sample = Determinizer.sample(input.view(), catalog, memory, sampleSeed);
            Map<PlayerId, Bot> bots = new HashMap<>();
            for (PlayerId p : sample.players().keySet()) {
                bots.put(p, p.equals(seat) ? self : new ReflexBot(p, catalog, PolicyProfile.DEFAULT, sampleSeed, planner));
            }
            for (Command c : candidates) {
                ReduceResult first;
                try {
                    first = engine.reduce(sample, c);
                } catch (RuntimeException e) {
                    continue;
                }
                if (!(first instanceof ReduceResult.Reduced reduced)) {
                    continue;
                }
                Map<PlayerId, SeatMemory> memories = new HashMap<>();
                for (PlayerId p : sample.players().keySet()) {
                    SeatMemory m = p.equals(seat) ? memory.afterCommand(c) : SeatMemory.fresh(p);
                    for (Event e : reduced.events()) {
                        m = m.afterEvent(EventRedactor.redact(e, p));
                    }
                    memories.put(p, m);
                }
                if (horizon.reached(reduced.state(), reduced.events())) {
                    scores.get(c)[i] = rollout.scoreOf(reduced.state(), seat);
                    continue;
                }
                Rollout.Result r = rollout.play(reduced.state(), seat, bots, memories, horizon, stepCap);
                if (r.completed()) {
                    scores.get(c)[i] = r.score();
                }
            }
        }
        List<Candidate> out = new ArrayList<>();
        for (Command c : candidates) {
            out.add(new Candidate(c, aggregate(scores.get(c), profile.temperament())));
        }
        return out;
    }

    /** Mean for most temperaments; the lower quartile for a defensive one (docs/architecture.md §5.8). */
    static double aggregate(double[] samples, Temperament temperament) {
        double[] valid = Arrays.stream(samples).filter(d -> !Double.isNaN(d)).sorted().toArray();
        if (valid.length == 0) {
            return Double.NaN;
        }
        if (temperament == Temperament.DEFENSIVE) {
            return valid[Math.min(valid.length - 1, valid.length / 4)];
        }
        return Arrays.stream(valid).average().orElse(Double.NaN);
    }
}
