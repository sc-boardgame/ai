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
            if (!info.get().placeable() && u.planets().stream().anyMatch(SituationReport.PlanetInfo::placeable)) {
                problems.add(where + ": no order may be placed there (PLAN-BG-040)");
            }
            if (o.type() == RoundPlan.OrderKind.MOBILIZE && o.moves().isEmpty()) {
                problems.add(where + ": a Mobilize needs at least one move");
            }
            for (RoundPlan.Move m : o.moves()) {
                if (m.count() <= 0) {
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
