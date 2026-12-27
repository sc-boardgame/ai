package ai.strategist.context;

import ai.api.CallKind;
import ai.api.GameReview;
import ai.api.Json;
import ai.api.Notebook;
import ai.api.Plan;
import ai.api.SituationReport;
import ai.strategist.Prompt;
import engine.catalog.Catalog;
import engine.catalog.Faction;
import java.util.List;

/**
 * Assembles the three-tier prompt of docs/architecture.md §5.6.2 from a {@link SituationReport}:
 * the static prefix for the report's faction and ruleset ({@link StaticPrefix}) with the notes from earlier games, the slow tier
 * (the last plan and its notes) and the volatile tier (phase, board, panels, hand, Event cards, beliefs, legal options, pre-evaluated
 * candidates, the delta of an urgent report). Runs in the strategist container; reads nothing but
 * the report and the catalog.
 */
public final class ContextBuilder {

    private final Catalog catalog;
    private final Notebook notebook;

    public ContextBuilder(Catalog catalog) {
        this(catalog, Notebook.EMPTY);
    }

    /** @param notebook the notes this seat plays by, the same all game long so that the prefix stays cached */
    public ContextBuilder(Catalog catalog, Notebook notebook) {
        this.catalog = catalog;
        this.notebook = notebook;
    }

    public Prompt prompt(SituationReport report) {
        return new Prompt(prefix(report.faction(), report.universe().opponents(), report.broodWar()), slowTier(report), volatileTier(report));
    }

    /** The prompt of a review, with the prefix the game was played with: it is cached, and holds the rules and the notes played by. */
    public Prompt prompt(GameReview review) {
        return new Prompt(prefix(review.faction(), review.opponents(), review.broodWar()), "", NotebookText.forReview(review));
    }

    private String prefix(String faction, List<String> opponents, boolean broodWar) {
        return StaticPrefix.forFaction(catalog, Faction.valueOf(faction), broodWar) + NotebookText.forPlay(notebook, faction, opponents, broodWar);
    }

    /** The per-round tier, rendered from the report alone. */
    public static String slowTier(SituationReport r) {
        StringBuilder out = new StringBuilder("# This game\n");
        if (r.budget().tokenCap() > 0) {
            out.append("Token budget: ").append(r.budget().tokensUsed()).append(" of ").append(r.budget().tokenCap()).append(" used.\n");
        }
        if (r.lastPlan().isPresent()) {
            Plan last = r.lastPlan().get();
            // Of the round before only its end is left, which would read as if it had been the whole plan.
            out.append(last.assumptions().round() == r.universe().round()
                    ? "\n## Your plan for this round, what is still open of it\n" + Json.write(last.plan())
                    : "\n## Your goal in round " + last.assumptions().round() + "\n" + last.plan().goal()).append('\n');
            if (!last.plan().notes().isEmpty()) {
                out.append("Your notes then: ").append(last.plan().notes()).append('\n');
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
            out.append(r.delta()).append('\n');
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
        if (r.callKind() == CallKind.CHOICE) {
            return out.append(question(r.question())).toString();
        }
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
        out.append(".\n");
        if (!r.candidates().isEmpty()) {
            out.append("\n## Plans written by rule that work (score at the round's end against simple opponents; higher is better)\n");
            for (SituationReport.Candidate c : r.candidates()) {
                out.append("- ").append(c.note()).append(" (").append(String.format(java.util.Locale.ROOT, "%.1f", c.score())).append("): ")
                        .append(c.command()).append('\n');
            }
        }
        out.append("\nAnswer with the plan JSON.\n");
        return out.toString();
    }

    private static String question(SituationReport.Question q) {
        StringBuilder out = new StringBuilder("\n## What you decide now\n").append(q.text()).append("\n\nOptions:\n");
        for (int i = 0; i < q.options().size(); i++) {
            out.append(i + 1).append(". ").append(q.options().get(i)).append('\n');
        }
        return out.append("\nThis is not a plan. Answer with one JSON object {\"why\": \"...\", \"picks\": [numbers]}: the numbers of the options you take, ")
                .append(q.most() == 1 ? "exactly one" : "at most " + q.most() + ", in the order to carry them out").append(".\n").toString();
    }
}
