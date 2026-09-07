package ai.strategist.context;

import ai.api.Json;
import ai.api.Plan;
import ai.api.SituationReport;
import ai.strategist.Prompt;
import engine.catalog.Catalog;
import engine.catalog.Faction;

/**
 * Assembles the three-tier prompt of docs/architecture.md §5.6.2 from a {@link SituationReport}:
 * the static prefix for the report's faction and ruleset ({@link StaticPrefix}), the slow tier
 * (profile, last plan with its deviations, the reflection memo the strategist wrote after the
 * round before) and the
 * volatile tier (phase, board, panels, hand, Event cards, beliefs, legal options, pre-evaluated
 * candidates, the delta of an urgent report). Runs in the strategist container; reads nothing but
 * the report and the catalog.
 */
public final class ContextBuilder {

    private final Catalog catalog;

    public ContextBuilder(Catalog catalog) {
        this.catalog = catalog;
    }

    public Prompt prompt(SituationReport report) {
        Faction faction = Faction.valueOf(report.faction());
        return new Prompt(StaticPrefix.forFaction(catalog, faction, report.broodWar()), slowTier(report), volatileTier(report));
    }

    /** The per-round tier, rendered from the report alone. */
    public static String slowTier(SituationReport r) {
        StringBuilder out = new StringBuilder("# This game\n");
        out.append("Doctrine: ").append(r.profile().doctrine()).append(". Temperament: ").append(r.profile().temperament())
                .append(". Plan within them.\n");
        if (r.budget().tokenCap() > 0) {
            out.append("Token budget: ").append(r.budget().tokensUsed()).append(" of ").append(r.budget().tokenCap()).append(" used.\n");
        }
        if (r.lastPlan().isPresent()) {
            Plan last = r.lastPlan().get();
            out.append("\n## Your last plan (").append(last.callKind().wire()).append(", round ").append(last.assumptions().round())
                    .append(")\n").append(Json.write(last.plan())).append('\n');
            if (!last.plan().notes().isEmpty()) {
                out.append("Your notes then: ").append(last.plan().notes()).append('\n');
            }
        }
        if (!r.memo().isEmpty()) {
            out.append("\n## Your reflection on the round before\n").append(r.memo()).append('\n');
        }
        if (!r.deviations().isEmpty()) {
            out.append("\n## Where the seat deviated from it\n");
            for (SituationReport.Deviation d : r.deviations()) {
                out.append("- ").append(d.kind().name().toLowerCase()).append(": ").append(d.intent()).append(" — ").append(d.reason()).append('\n');
            }
        }
        return out.toString();
    }

    /** The per-call tier. */
    public static String volatileTier(SituationReport r) {
        StringBuilder out = new StringBuilder("# Now\n");
        out.append("Call: ").append(r.callKind().wire()).append(r.priority() == ai.api.Priority.URGENT ? " (urgent)" : "")
                .append(". You are ").append(r.seat()).append(". ").append(r.phase()).append(".\n");
        if (!r.delta().isEmpty()) {
            out.append("What changed since your plan: ").append(r.delta()).append('\n');
        }
        out.append("\n## Board\n").append(r.board());
        out.append("\n## Players\n").append(r.panels());
        out.append("\n## Your hand (").append(r.hand().size()).append(")\n");
        for (SituationReport.CardText c : r.hand()) {
            out.append("- ").append(c.name()).append(" [").append(c.id()).append("]: ").append(c.text()).append('\n');
        }
        if (!r.eventCardsHeld().isEmpty()) {
            out.append("\n## Your Event cards\n");
            for (String e : r.eventCardsHeld()) {
                out.append("- ").append(e).append('\n');
            }
        }
        out.append("\n## Beliefs\n").append(r.beliefs());
        out.append("\n## Legal options\n");
        out.append("Planets where you may place an order (PLAN-BG-040): ");
        boolean any = false;
        for (SituationReport.PlanetInfo p : r.universe().planets()) {
            if (p.placeable()) {
                out.append(p.name()).append(" [").append(p.id()).append("], ");
                any = true;
            }
        }
        if (any) {
            out.setLength(out.length() - 2);
        } else {
            out.append("none right now");
        }
        out.append(".\nAll planets: ");
        for (SituationReport.PlanetInfo p : r.universe().planets()) {
            out.append(p.name()).append(" [").append(p.id()).append("] ").append(p.areas()).append(" areas, ");
        }
        out.setLength(out.length() - 2);
        out.append(".\nPlays: ").append(String.join(", ", r.universe().plays())).append(".\n");
        if (!r.candidates().isEmpty()) {
            out.append("\n## Pre-evaluated candidates (score by the evaluator; higher is better)\n");
            for (SituationReport.Candidate c : r.candidates()) {
                out.append("- ").append(c.command()).append(": ").append(String.format(java.util.Locale.ROOT, "%.1f", c.score()));
                if (!c.note().isEmpty()) {
                    out.append(" — ").append(c.note());
                }
                out.append('\n');
            }
        }
        if (r.callKind() == ai.api.CallKind.REFLECTION) {
            out.append("\nThis is a reflection call: the round is over and nothing you answer now is executed. ")
                    .append("In notes, write the memo your next round's plan will read — what your plan expected, what actually ")
                    .append("happened (above, under what changed), and what to do differently — in two to four sentences. ")
                    .append("Leave plays, orders and contingencies empty.\n");
        } else {
            out.append("\nAnswer with the plan JSON.\n");
        }
        return out.toString();
    }
}
