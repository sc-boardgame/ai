package ai.playbook;

import ai.api.Directive;
import ai.api.RoundPlan;
import ai.api.SituationReport.Deviation;
import ai.brain.plan.OrderPlanner;
import ai.brain.plan.RankedPlacement;
import ai.brain.reflex.Situation;
import ai.brain.seat.PlacedOrder;
import engine.command.Command;
import engine.state.OrderType;
import engine.state.PlanetId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The order planner that honours a strategist's plan (docs/architecture.md §5.6 "Contract with
 * the lower layers", §5.13): wraps {@link PlaybookOrderPlanner} and ranks first the steps of the
 * plan's plays (grounded through {@link PlayFinder}, so an infeasible play is a reported deviation,
 * not a blind placement), then the plan's orders, and above both the directives of contingencies
 * that fired. Every departure is reported as data: {@code ILLEGAL} when the plan names something
 * the board does not offer, {@code DOMINATED} when the reflex planner judges the placement
 * harmful. Without advice it is exactly the playbook planner.
 */
public final class PlanAwareOrderPlanner implements OrderPlanner {

    public static final String NAME = "playbook.planAware";

    /** What the plan says for this placement: the round plan and the contingency directives that fired. */
    public record Advice(RoundPlan plan, List<Directive> directives, int planVersion) {
        public Advice {
            directives = List.copyOf(directives);
        }
    }

    /** Where the advice comes from; the Hard seat supplies its current plan. */
    public interface PlanSource {
        Optional<Advice> adviceFor(Situation s);
    }

    /** A ranking plus the deviations it reports. */
    public record Ranking(List<RankedPlacement> placements, List<Deviation> deviations) {
    }

    private static final double DIRECTIVE_BONUS = 1000;
    private static final double PLAY_BONUS = 500;
    private static final double ORDER_BONUS = 200;

    private final PlaybookOrderPlanner inner = new PlaybookOrderPlanner();
    private final PlanSource source;
    private final Consumer<List<Deviation>> deviations;

    public PlanAwareOrderPlanner(PlanSource source, Consumer<List<Deviation>> deviations) {
        this.source = source;
        this.deviations = deviations;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public List<RankedPlacement> rank(Situation s, List<Command.PlaceOrder> offered) {
        Optional<Advice> advice = source.adviceFor(s);
        if (advice.isEmpty()) {
            return inner.rank(s, offered);
        }
        Ranking r = rankWithPlan(s, offered, advice.get());
        deviations.accept(r.deviations());
        return r.placements();
    }

    /** The pure core: the playbook ranking with the plan's bonuses applied and deviations collected. */
    public Ranking rankWithPlan(Situation s, List<Command.PlaceOrder> offered, Advice advice) {
        RoundPlan plan = advice.plan();
        List<Deviation> out = new ArrayList<>();
        Map<Command.PlaceOrder, Double> bonus = new HashMap<>();
        Map<Command.PlaceOrder, String> label = new HashMap<>();
        int cycle = s.memory().ownOrders().size() + 1;

        for (Directive d : advice.directives()) {
            if (d.hasOrder()) {
                Optional<Command.PlaceOrder> c = find(offered, d.orderType(), d.planet());
                if (c.isPresent()) {
                    boost(bonus, label, c.get(), DIRECTIVE_BONUS, "contingency");
                } else {
                    out.add(new Deviation(Deviation.Kind.ILLEGAL, "contingency " + d.orderType() + " on " + d.planet(),
                            "not offered this cycle (PLAN-BG-040, or no token of that type left)"));
                }
            }
            if (d.hasPlay()) {
                play(s, offered, new RoundPlan.PlayChoice(d.play(), d.target(), "", 0), DIRECTIVE_BONUS, cycle, bonus, label, out);
            }
        }
        List<RoundPlan.PlayChoice> plays = new ArrayList<>(plan.plays());
        plays.sort(java.util.Comparator.comparingInt(RoundPlan.PlayChoice::priority));
        for (RoundPlan.PlayChoice choice : plays) {
            play(s, offered, choice, PLAY_BONUS - 10.0 * Math.max(0, choice.priority()), cycle, bonus, label, out);
        }
        List<PlacedOrder> placed = new ArrayList<>(s.memory().ownOrders());
        for (RoundPlan.OrderIntent intent : plan.orders()) {
            if (removeMatching(placed, intent)) {
                continue; // already on the board this round
            }
            Optional<Command.PlaceOrder> c = find(offered, intent.type().name(), intent.planet());
            if (c.isPresent()) {
                double fit = PlaybookOrderPlanner.timingFit(timing(intent.stackPreference()), cycle);
                boost(bonus, label, c.get(), ORDER_BONUS * fit, "plan");
            } else {
                out.add(new Deviation(Deviation.Kind.ILLEGAL, intent.type() + " on " + intent.planet(),
                        "not offered this cycle (PLAN-BG-040, or no token of that type left)"));
            }
        }

        List<RankedPlacement> placements = new ArrayList<>();
        for (RankedPlacement base : inner.rank(s, offered)) {
            Command.PlaceOrder c = base.command();
            Double b = bonus.get(c);
            if (b == null) {
                placements.add(base);
                continue;
            }
            if (base.score() < 0) {
                // The reflex planner judges this placement harmful (e.g. a Build above our own
                // Mobilize executes first, PLAN-BG-080): the plan is advice, the numbers win.
                out.add(new Deviation(Deviation.Kind.DOMINATED, c.type() + " on " + c.planet().name(),
                        "the order planner scores it " + String.format(java.util.Locale.ROOT, "%.1f", base.score())));
                placements.add(base);
                continue;
            }
            Optional<String> instance = base.playInstance().or(() -> Optional.ofNullable(label.get(c)).filter(l -> l.contains("(")));
            placements.add(new RankedPlacement(c, base.score() + b, instance));
        }
        return new Ranking(placements, out);
    }

    private void play(Situation s, List<Command.PlaceOrder> offered, RoundPlan.PlayChoice choice, double weight, int cycle,
                      Map<Command.PlaceOrder, Double> bonus, Map<Command.PlaceOrder, String> label, List<Deviation> out) {
        Map<String, Integer> placedSteps = new HashMap<>();
        for (PlacedOrder o : s.memory().ownOrders()) {
            o.playInstance().ifPresent(id -> placedSteps.merge(id, 1, Integer::sum));
        }
        List<PlayInstance> feasible = PlayFinder.find(s.board(), s.memory(), s.profile().temperament()).stream()
                .filter(p -> p.play().name().equals(choice.play()) && p.target().name().equals(choice.target()))
                .toList();
        if (feasible.isEmpty()) {
            out.add(new Deviation(Deviation.Kind.ILLEGAL, choice.play() + "(" + choice.target() + ")",
                    Playbook.byName(choice.play()).isEmpty() ? "no such play" : "preconditions not met on this board"));
            return;
        }
        PlayInstance instance = feasible.get(0);
        int done = placedSteps.getOrDefault(instance.id(), 0);
        List<PlayInstance.Step> steps = instance.steps();
        if (done >= steps.size()) {
            return; // the play is fully placed this round
        }
        PlayInstance.Step next = steps.get(done);
        if (PlayFinder.wouldCoverLaterStep(instance, next, s.memory())) {
            out.add(new Deviation(Deviation.Kind.ILLEGAL, instance.id(),
                    "its next step " + next.type() + " on " + next.planet().name()
                            + " would cover our own " + steps.get(next.mustStayBelow()).type() + " there (PLAN-BG-080)"));
            return;
        }
        Optional<Command.PlaceOrder> c = find(offered, next.type().name(), next.planet().name());
        if (c.isPresent()) {
            boost(bonus, label, c.get(), weight * PlaybookOrderPlanner.timingFit(next.timing(), cycle), instance.id());
        } else {
            out.add(new Deviation(Deviation.Kind.ILLEGAL, instance.id(),
                    "its next step " + next.type() + " on " + next.planet().name() + " is not offered this cycle"));
        }
    }

    private static void boost(Map<Command.PlaceOrder, Double> bonus, Map<Command.PlaceOrder, String> label,
                              Command.PlaceOrder c, double amount, String why) {
        if (amount > bonus.getOrDefault(c, 0.0)) {
            bonus.put(c, amount);
            label.put(c, why);
        }
    }

    private static Optional<Command.PlaceOrder> find(List<Command.PlaceOrder> offered, String type, String planet) {
        OrderType t;
        try {
            t = OrderType.valueOf(type);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        PlanetId p = new PlanetId(planet);
        // Prefer the normal token; a special one only when nothing else matches.
        return offered.stream().filter(c -> c.type() == t && c.planet().equals(p))
                .min(java.util.Comparator.comparing(Command.PlaceOrder::special));
    }

    private static boolean removeMatching(List<PlacedOrder> placed, RoundPlan.OrderIntent intent) {
        for (int i = 0; i < placed.size(); i++) {
            PlacedOrder o = placed.get(i);
            if (o.type().name().equals(intent.type().name()) && o.planet().name().equals(intent.planet())) {
                placed.remove(i);
                return true;
            }
        }
        return false;
    }

    static Play.Timing timing(RoundPlan.StackPreference p) {
        return switch (p) {
            case EARLY -> Play.Timing.EARLY;
            case LATE -> Play.Timing.LATE;
            case ANY -> Play.Timing.ANY;
        };
    }
}
