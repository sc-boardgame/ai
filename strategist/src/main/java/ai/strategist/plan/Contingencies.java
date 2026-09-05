package ai.strategist.plan;

import ai.api.Contingency;
import ai.api.RoundPlan;
import ai.api.Trigger;
import java.util.ArrayList;
import java.util.List;

/**
 * Evaluates a plan's contingencies against the {@link Facts} of a situation (docs/architecture.md
 * §5.10 "Contingencies instead of re-planning"): a pure function over the fixed trigger vocabulary
 * of {@link ai.api.TriggerKind}. The matching contingencies, in plan order, are what the fast
 * layers act on — and what the surprise score of §5.11 subtracts.
 */
public final class Contingencies {

    private Contingencies() {
    }

    public static List<Contingency> matching(RoundPlan plan, Facts facts) {
        List<Contingency> out = new ArrayList<>();
        for (Contingency c : plan.contingencies()) {
            if (fires(c.trigger(), facts)) {
                out.add(c);
            }
        }
        return out;
    }

    public static boolean fires(Trigger t, Facts f) {
        return switch (t.kind()) {
            case ORDER_REVEALED_ON_PLANET -> f.revealedThisRound().stream().anyMatch(r -> r.planet().equals(t.planet())
                    && (t.player().isEmpty() || r.owner().equals(t.player())));
            case ENEMY_ORDER_PLACED_ON_PLANET -> f.planetsWithEnemyOrders().contains(t.planet());
            case BASE_LOST -> t.planet().isEmpty() ? !f.basesLost().isEmpty() : f.basesLost().contains(t.planet());
            case BATTLE_LOST -> t.planet().isEmpty() ? !f.battlesLost().isEmpty() : f.battlesLost().contains(t.planet());
            case BATTLE_WON -> t.planet().isEmpty() ? !f.battlesWon().isEmpty() : f.battlesWon().contains(t.planet());
            case CP_DELTA -> f.cpDeltaVsLeader() >= t.value();
            case END_DRAWS_NEAR_COUNT -> f.endDrawsNear() >= t.value();
            case STAGE_REACHED -> f.stage() >= t.value();
        };
    }

    /** Whether any contingency of the plan answers a surprise on {@code planet}. */
    public static boolean covers(RoundPlan plan, String planet, Facts facts) {
        return plan.contingencies().stream().anyMatch(c -> fires(c.trigger(), facts)
                && (c.trigger().planet().equals(planet) || c.then().planet().equals(planet) || c.then().target().equals(planet)));
    }
}
