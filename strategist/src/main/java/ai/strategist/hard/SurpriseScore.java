package ai.strategist.hard;

import ai.api.RoundPlan;
import ai.strategist.plan.Contingencies;
import ai.strategist.plan.Facts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The surprise score of docs/architecture.md §5.11: a fixed set of detectors over the previous
 * and the current {@link Snapshot} and the plan, each with a weight; contingencies in the plan
 * that answer a detected surprise subtract it. A pure function; the Hard seat maps the total to a
 * {@link WaitMode}.
 */
public final class SurpriseScore {

    /** One detector that fired, on which planet (empty for tempo), with its weight. */
    public record Contribution(Detector detector, String planet, double weight) {
    }

    public enum Detector {
        /** An enemy order newly on a planet we hold or plan to act on. */
        ENEMY_ORDER_ON_HELD_PLANET(3.0),
        /** An enemy token now sits above one of ours: our placement is covered. */
        PLANNED_PLACEMENT_COVERED(2.0),
        /** Enemy force newly able to reach a planet we hold. */
        NEW_REACH(2.0),
        /** A base or resource card lost outside the plan. */
        LOSS_OUTSIDE_PLAN(2.0),
        /** The End Draws Near, a stage reached, an opponent's conquest-point jump. */
        TEMPO_SHIFT(1.5);

        private final double weight;

        Detector(double weight) {
            this.weight = weight;
        }

        public double weight() {
            return weight;
        }
    }

    public record Score(double total, List<Contribution> contributions, List<Contribution> answered) {
        /** What changed, in words — the delta of an urgent report (docs/architecture.md §5.11). */
        public String delta() {
            List<String> parts = new ArrayList<>();
            for (Contribution c : contributions) {
                parts.add(c.detector().name().toLowerCase().replace('_', ' ') + (c.planet().isEmpty() ? "" : " on " + c.planet()));
            }
            return String.join("; ", parts);
        }
    }

    private SurpriseScore() {
    }

    public static Score score(String seat, Snapshot now, Optional<Snapshot> previous, Facts facts, Optional<RoundPlan> plan) {
        List<Contribution> found = new ArrayList<>();
        Set<String> interesting = new HashSet<>(now.heldPlanets());
        plan.ifPresent(p -> {
            p.orders().forEach(o -> interesting.add(o.planet()));
            p.plays().forEach(c -> interesting.add(c.target()));
            p.holdAreas().forEach(a -> interesting.add(a.planet()));
        });
        for (String planet : now.enemyOrderPlanets()) {
            boolean isNew = previous.map(prev -> !prev.enemyOrderPlanets().contains(planet)).orElse(true);
            if (isNew && interesting.contains(planet)) {
                found.add(new Contribution(Detector.ENEMY_ORDER_ON_HELD_PLANET, planet, Detector.ENEMY_ORDER_ON_HELD_PLANET.weight()));
            }
        }
        for (String planet : now.coveredPlanets()) {
            boolean isNew = previous.map(prev -> !prev.coveredPlanets().contains(planet)).orElse(true);
            if (isNew) {
                found.add(new Contribution(Detector.PLANNED_PLACEMENT_COVERED, planet, Detector.PLANNED_PLACEMENT_COVERED.weight()));
            }
        }
        if (previous.isPresent()) {
            Snapshot prev = previous.get();
            for (String planet : now.heldPlanets()) {
                double before = prev.threat().getOrDefault(planet, 0.0);
                double after = now.threat().getOrDefault(planet, 0.0);
                if (after > before && before == 0) {
                    found.add(new Contribution(Detector.NEW_REACH, planet, Detector.NEW_REACH.weight()));
                }
            }
            for (String planet : facts.basesLost()) {
                found.add(new Contribution(Detector.LOSS_OUTSIDE_PLAN, planet, Detector.LOSS_OUTSIDE_PLAN.weight()));
            }
            if (now.ownResourceCards() < prev.ownResourceCards()) {
                found.add(new Contribution(Detector.LOSS_OUTSIDE_PLAN, "", Detector.LOSS_OUTSIDE_PLAN.weight()));
            }
            boolean tempo = now.endDrawsNear() > prev.endDrawsNear() || now.stage() > prev.stage();
            for (var e : now.conquestPoints().entrySet()) {
                if (e.getValue() - prev.conquestPoints().getOrDefault(e.getKey(), 0) >= 3
                        && !e.getKey().equals(seat)) {
                    tempo = true;
                }
            }
            if (tempo) {
                found.add(new Contribution(Detector.TEMPO_SHIFT, "", Detector.TEMPO_SHIFT.weight()));
            }
        }
        List<Contribution> answered = new ArrayList<>();
        List<Contribution> open = new ArrayList<>();
        List<ai.api.Contingency> fired = plan.map(p -> Contingencies.matching(p, facts)).orElse(List.of());
        for (Contribution c : found) {
            boolean covered = plan.isPresent() && (c.planet().isEmpty()
                    ? fired.stream().anyMatch(k -> answers(c.detector(), k.trigger().kind()))
                    : Contingencies.covers(plan.get(), c.planet(), facts));
            (covered ? answered : open).add(c);
        }
        double total = open.stream().mapToDouble(Contribution::weight).sum();
        return new Score(total, open, answered);
    }

    /** Whether a planet-less contingency of kind {@code kind} answers a planet-less surprise of {@code detector}. */
    static boolean answers(Detector detector, ai.api.TriggerKind kind) {
        return switch (detector) {
            case TEMPO_SHIFT -> kind == ai.api.TriggerKind.CP_DELTA || kind == ai.api.TriggerKind.END_DRAWS_NEAR_COUNT
                    || kind == ai.api.TriggerKind.STAGE_REACHED;
            case LOSS_OUTSIDE_PLAN -> kind == ai.api.TriggerKind.BASE_LOST || kind == ai.api.TriggerKind.BATTLE_LOST;
            default -> false;
        };
    }
}
