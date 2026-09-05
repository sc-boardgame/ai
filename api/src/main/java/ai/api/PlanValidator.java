package ai.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Checks a {@link RoundPlan} against the {@link SituationReport} it answers (docs/architecture.md
 * §5.6.2 "validation rejects a plan that names anything that is not on the board or not legal"):
 * every planet id must be in the report's universe, every area index within that planet, every
 * play name in the playbook, every order on a planet where we may place one, every contingency
 * trigger and directive well-formed for its kind. Pure; returns the problems found (empty = valid).
 */
public final class PlanValidator {

    private PlanValidator() {
    }

    public static List<String> validate(RoundPlan plan, SituationReport report) {
        List<String> problems = new ArrayList<>();
        SituationReport.Universe u = report.universe();
        for (RoundPlan.PlayChoice p : plan.plays()) {
            if (!u.plays().contains(p.play())) {
                problems.add("plays: unknown play " + p.play());
            }
            planet(u, p.target(), "plays[" + p.play() + "].target", problems);
            if (!p.source().isEmpty()) {
                planet(u, p.source(), "plays[" + p.play() + "].source", problems);
            }
        }
        for (RoundPlan.OrderIntent o : plan.orders()) {
            Optional<SituationReport.PlanetInfo> info = planet(u, o.planet(), "orders." + o.type(), problems);
            if (info.isPresent() && !info.get().placeable() && u.planets().stream().anyMatch(SituationReport.PlanetInfo::placeable)) {
                problems.add("orders: " + o.type() + " on " + o.planet() + " is not a legal placement (PLAN-BG-040)");
            }
        }
        for (RoundPlan.AreaRef a : plan.holdAreas()) {
            area(u, a.planet(), a.area(), "holdAreas", problems);
        }
        for (RoundPlan.AreaRef a : plan.targetAreas()) {
            area(u, a.planet(), a.area(), "targetAreas", problems);
        }
        for (RoundPlan.Posture p : plan.postures()) {
            planet(u, p.planet(), "postures", problems);
            for (int a : p.mustHold()) {
                area(u, p.planet(), a, "postures[" + p.planet() + "].mustHold", problems);
            }
        }
        for (Contingency c : plan.contingencies()) {
            trigger(u, c.trigger(), problems);
            directive(u, c.then(), problems);
        }
        return problems;
    }

    /** Convenience: valid iff {@link #validate} finds nothing. */
    public static boolean isValid(RoundPlan plan, SituationReport report) {
        return validate(plan, report).isEmpty();
    }

    private static Optional<SituationReport.PlanetInfo> planet(
            SituationReport.Universe u, String id, String where, List<String> problems) {
        Optional<SituationReport.PlanetInfo> info = u.planet(id);
        if (info.isEmpty()) {
            problems.add(where + ": unknown planet " + id);
        }
        return info;
    }

    private static void area(SituationReport.Universe u, String planet, int area, String where, List<String> problems) {
        planet(u, planet, where, problems).ifPresent(info -> {
            if (area < 0 || area >= info.areas()) {
                problems.add(where + ": " + planet + " has no area " + area);
            }
        });
    }

    private static void trigger(SituationReport.Universe u, Trigger t, List<String> problems) {
        switch (t.kind()) {
            case ORDER_REVEALED_ON_PLANET, ENEMY_ORDER_PLACED_ON_PLANET -> {
                if (t.planet().isEmpty()) {
                    problems.add("contingencies: " + t.kind() + " needs a planet");
                } else {
                    planet(u, t.planet(), "contingencies." + t.kind(), problems);
                }
                if (!t.player().isEmpty() && !u.players().contains(t.player())) {
                    problems.add("contingencies: unknown player " + t.player());
                }
            }
            case BASE_LOST, BATTLE_LOST, BATTLE_WON -> {
                if (!t.planet().isEmpty()) {
                    planet(u, t.planet(), "contingencies." + t.kind(), problems);
                }
            }
            case CP_DELTA, END_DRAWS_NEAR_COUNT -> {
                if (t.value() <= 0) {
                    problems.add("contingencies: " + t.kind() + " needs a positive value");
                }
            }
            case STAGE_REACHED -> {
                if (t.value() < 1 || t.value() > 3) {
                    problems.add("contingencies: STAGE_REACHED needs a stage 1-3");
                }
            }
        }
    }

    private static void directive(SituationReport.Universe u, Directive d, List<String> problems) {
        if (d.hasPlay()) {
            if (!u.plays().contains(d.play())) {
                problems.add("contingencies.then: unknown play " + d.play());
            }
            if (!d.target().isEmpty()) {
                planet(u, d.target(), "contingencies.then.target", problems);
            }
        }
        if (!d.orderType().isEmpty()) {
            try {
                RoundPlan.OrderKind.valueOf(d.orderType());
            } catch (IllegalArgumentException e) {
                problems.add("contingencies.then: unknown order type " + d.orderType());
            }
            if (d.planet().isEmpty()) {
                problems.add("contingencies.then: an order needs a planet");
            } else {
                planet(u, d.planet(), "contingencies.then.planet", problems);
            }
        }
        if (!d.hasPlay() && !d.hasOrder() && d.note().isEmpty()) {
            problems.add("contingencies.then: empty directive");
        }
    }
}
