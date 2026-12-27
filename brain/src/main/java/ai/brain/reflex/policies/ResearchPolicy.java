package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.eval.TechnologyFit;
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
 * technology with the most copies ({@code RCH-BG-050}) among those for units we field or could
 * build ({@link TechnologyFit}), and for a special Research order prefer the extra Event card
 * ({@code SPO-BG-100}).
 */
public final class ResearchPolicy implements Policy {

    public static final String NAME = "reflex.research";

    /** Added for a technology whose units the seat fields now; well above the spread of the other terms. */
    static final double FIELDED_BONUS = 2;
    /** Taken from a technology whose units the seat can neither field nor build. */
    static final double UNREACHABLE_PENALTY = 3;

    /** Whether a technology's Combat-deck card matches one of our units that can target flying units. */
    static boolean matchesAntiAirUnit(Board b, CardDef.TechnologyCard t) {
        engine.catalog.UnitIconSet icons = switch (t.outcome()) {
            case engine.catalog.TechnologyOutcome.JoinsCombatDeckAsStandard js -> js.matchingUnits();
            case engine.catalog.TechnologyOutcome.JoinsCombatDeckAsReinforcement jr -> jr.matchingUnits();
            default -> null;
        };
        if (icons == null) {
            return false;
        }
        for (engine.state.Unit u : b.state().units().values()) {
            if (engine.query.UnitQuery.controllerOf(u).equals(b.me())) {
                engine.catalog.UnitDef def = b.def(u.id());
                if (def.canTargetFlying() && icons.matches(def, u)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public Optional<Decision> decide(Situation s) {
        Optional<Command.DrawResearchCombatCards> draw = s.offered(Command.DrawResearchCombatCards.class).stream().findFirst();
        if (draw.isPresent()) {
            return Optional.of(s.decide(draw.get(), NAME));
        }
        // SCEN-BW-440: a Bunkers card back in the hand for one gas is the best buy of the scenario.
        Optional<Command.RepairBunker> repair = s.offered(Command.RepairBunker.class).stream().findFirst();
        if (repair.isPresent()) {
            return Optional.of(s.decide(repair.get(), NAME));
        }
        Board b = s.board();
        boolean enemyFlyers = false;
        for (engine.state.Unit u : b.state().units().values()) {
            if (!engine.query.UnitQuery.controllerOf(u).equals(b.me()) && b.def(u.id()).type() == engine.catalog.UnitType.FLYING) {
                enemyFlyers = true;
                break;
            }
        }
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PurchaseTechnology c : s.offered(Command.PurchaseTechnology.class)) {
            int copies = 0;
            int cost = 0;
            boolean antiAir = false;
            TechnologyFit fit = TechnologyFit.FIELDED;
            for (CardId id : b.mine().technologyDeck()) {
                if (b.catalog().cards().get(id) instanceof CardDef.TechnologyCard t && t.techName().equals(c.techName())) {
                    if (copies == 0) {
                        fit = TechnologyFit.of(b, t);
                    }
                    copies++;
                    cost = t.cost().mineral() + t.cost().gas();
                    antiAir |= matchesAntiAirUnit(b, t);
                }
            }
            double score = 2 + cost + copies * 0.5;
            // A technology is only worth what the units it is for can do with it: one for units we
            // field now outranks one for units we could build, and one for units we can neither field
            // nor build ({@code UNIT-BG-040}, {@code BLG-BG-070}) sinks below every usable one.
            score += switch (fit) {
                case FIELDED -> FIELDED_BONUS;
                case BUILDABLE -> 0;
                case UNREACHABLE -> -UNREACHABLE_PENALTY;
            };
            // §6.5: the measured value table, plus the opponent adjustment — flyers on the board make
            // technologies for our anti-air units worth more.
            score += ai.brain.eval.TechValues.bundled().value(b.faction(b.me()), c.techName()) * 10;
            if (enemyFlyers && antiAir) {
                score += 2;
            }
            int pathIndex = s.profile().techPath().indexOf(c.techName());
            if (pathIndex >= 0) {
                score += 20 - pathIndex;
            }
            candidates.add(new Candidate(c, score));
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
