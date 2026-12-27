package ai.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Checks that a {@link RoundPlan} names only things the {@link SituationReport} it answers knows:
 * planets, areas, placeable orders. Whether the plan <em>works</em> is found out by playing it in
 * the engine, not here. Pure; returns the problems found (empty = valid).
 */
public final class PlanValidator {

    private PlanValidator() {
    }

    /** What is wrong with the body that answers {@code report}: a plan, or a choice between its options. */
    public static List<String> validate(Plan answer, SituationReport report) {
        return report.callKind() == CallKind.CHOICE ? validate(answer.choice(), report.question()) : validate(answer.plan(), report);
    }

    static List<String> validate(Choice choice, SituationReport.Question question) {
        List<String> problems = new ArrayList<>();
        if (choice.picks().isEmpty()) {
            problems.add("picks: none");
        }
        if (choice.picks().size() > question.most()) {
            problems.add("picks: " + choice.picks().size() + ", at most " + question.most() + " may be taken");
        }
        for (int pick : choice.picks()) {
            if (pick < 1 || pick > question.options().size()) {
                problems.add("picks: there is no option " + pick);
            }
        }
        return problems;
    }

    public static List<String> validate(RoundPlan plan, SituationReport report) {
        List<String> problems = new ArrayList<>();
        SituationReport.Universe u = report.universe();
        if (plan.orders().isEmpty()) {
            problems.add("orders: the plan has none");
        }
        int n = 0;
        for (RoundPlan.Order o : plan.orders()) {
            String where = "order " + ++n + " (" + o.type() + " " + o.planet() + ")";
            Optional<SituationReport.PlanetInfo> info = u.planet(o.planet());
            if (info.isEmpty()) {
                problems.add(where + ": unknown planet");
                continue;
            }
            // Once tokens lie on the board the plan lists them too, wherever they are.
            if (u.cycle() == 1 && !info.get().placeable() && u.planets().stream().anyMatch(SituationReport.PlanetInfo::placeable)) {
                problems.add(where + ": no order may be placed there (PLAN-BG-040)");
            }
            boolean defend = o.type() == RoundPlan.OrderKind.DEFEND;
            if (defend && o.moves().stream().mapToInt(RoundPlan.Move::toArea).distinct().count() != 1) {
                problems.add(where + ": a Defend needs moves into exactly one area, the one that gets the guard token");
            }
            for (RoundPlan.Move m : o.moves()) {
                if (m.count() < (defend ? 0 : 1)) {
                    problems.add(where + ": " + m.unit() + " has count " + m.count());
                }
                area(where, info.get(), m.toArea(), false, problems);
                if (!m.from().isEmpty()) {
                    Optional<SituationReport.PlanetInfo> from = u.planet(m.from());
                    if (from.isEmpty()) {
                        problems.add(where + ": unknown planet " + m.from());
                    } else {
                        area(where, from.get(), m.fromArea(), true, problems);
                    }
                }
            }
            for (RoundPlan.Buy b : o.buys()) {
                area(where, info.get(), b.area(), true, problems);
                if (b.item().equalsIgnoreCase("transport") && u.planet(b.toPlanet()).isEmpty()) {
                    problems.add(where + ": a transport needs toPlanet, a planet id");
                }
            }
        }
        if (plan.orders().stream().filter(o -> o.type() == RoundPlan.OrderKind.DEFEND).count() > 1) {
            problems.add("orders: only one Defend may be used in a round (DEF-BW-050)");
        }
        return problems;
    }

    public static boolean isValid(RoundPlan plan, SituationReport report) {
        return validate(plan, report).isEmpty();
    }

    private static void area(String where, SituationReport.PlanetInfo planet, int area, boolean any, List<String> problems) {
        if (area >= planet.areas() || area < (any ? RoundPlan.ANY_AREA : 0)) {
            problems.add(where + ": " + planet.id() + " has no area " + area);
        }
    }
}
