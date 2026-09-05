package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.CardDef;
import engine.command.Command;
import engine.state.CardId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Research order ({@code RCH-BG-020}): always take the three Combat cards ({@code RCH-BG-040};
 * hands are only trimmed at Regrouping, {@code REGR-BG-180}), buy the most expensive affordable
 * technology with the most copies ({@code RCH-BG-050}), and for a special Research order prefer the
 * extra Event card ({@code SPO-BG-100}).
 */
public final class ResearchPolicy implements Policy {

    public static final String NAME = "reflex.research";

    @Override
    public Optional<Decision> decide(Situation s) {
        Optional<Command.DrawResearchCombatCards> draw = s.offered(Command.DrawResearchCombatCards.class).stream().findFirst();
        if (draw.isPresent()) {
            return Optional.of(s.decide(draw.get(), NAME));
        }
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PurchaseTechnology c : s.offered(Command.PurchaseTechnology.class)) {
            int copies = 0;
            int cost = 0;
            for (CardId id : b.mine().technologyDeck()) {
                if (b.catalog().cards().get(id) instanceof CardDef.TechnologyCard t && t.techName().equals(c.techName())) {
                    copies++;
                    cost = t.cost().mineral() + t.cost().gas();
                }
            }
            candidates.add(new Candidate(c, 2 + cost + copies * 0.5));
        }
        if (!candidates.isEmpty()) {
            return Optional.of(recomposed(s, s.choose(candidates, s.profile().temperature().strategic(), NAME)));
        }
        List<Command.ChooseSpecialResearchCapability> special = s.offered(Command.ChooseSpecialResearchCapability.class);
        if (!special.isEmpty()) {
            List<Candidate> choices = new ArrayList<>();
            for (Command.ChooseSpecialResearchCapability c : special) {
                choices.add(new Candidate(c, c.card().isPresent() ? 2 : 1));
            }
            return Optional.of(s.choose(choices, 0.0, NAME));
        }
        return s.offered(Command.PassResearchStep.class).stream().findFirst().map(p -> s.decide(p, NAME));
    }

    /** docs/architecture.md §6.1: the engine's canonical payment is replaced by the planner's composition. */
    private static Decision recomposed(Situation s, Decision d) {
        engine.command.Command c = ai.brain.reflex.PaymentPlanner.recompose(s.board(), d.command());
        return c.equals(d.command()) ? d : new Decision(c, d.cluster(), d.provider(), d.candidates(), d.playInstance());
    }
}
