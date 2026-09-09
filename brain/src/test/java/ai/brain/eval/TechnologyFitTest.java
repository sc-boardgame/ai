package ai.brain.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.reflex.policies.ResearchPolicy;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import engine.catalog.CardDef;
import engine.catalog.CatalogFixtures;
import engine.catalog.TechnologyOutcome;
import engine.catalog.UnitIconSet;
import engine.command.Command;
import engine.state.CardId;
import engine.state.Frame;
import engine.state.PlayerId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * ui-browser#71's second report: a Protoss seat with Zealots, Dragoons and a Gateway bought
 * Cloaking Field, which does nothing without an Arbiter — a Stargate and a unit away. A
 * technology is for the units its card names, and the Research scorer must read them.
 */
class TechnologyFitTest {

    private static CardDef.TechnologyCard protossTech(String name) {
        for (CardDef def : CatalogFixtures.m1Stub().cards().values()) {
            if (def instanceof CardDef.TechnologyCard t && t.techName().equals(name)
                    && t.cardText().contains("Arbiter") == name.equals("Cloaking Field")) {
                return t;
            }
        }
        throw new AssertionError("no Protoss technology " + name);
    }

    private static CardDef.TechnologyCard terranTech(String name) {
        for (CardDef def : CatalogFixtures.m1Stub().cards().values()) {
            if (def instanceof CardDef.TechnologyCard t && t.techName().equals(name)) {
                return t;
            }
        }
        throw new AssertionError("no Terran technology " + name);
    }

    /**
     * Charon Boosters (Terran, Brood War): "if you are the defender and have a Goliath in the
     * battle, your opponent must destroy one of his participating flying units". A Raynor seat with
     * Marines, Firebats and a Barracks bought it — the ability's own-unit gate was read as no
     * requirement at all, so the technology scored as fielded.
     */
    @Test
    void anOwnUnitGateOnAForcedDestroyAbilityNamesThatUnit() {
        assertEquals(List.of(UnitIconSet.of(CatalogFixtures.TERRAN_GOLIATH)),
                TechnologyFit.requiredUnits(terranTech("Charon Boosters")));
    }

    @Test
    void aTechnologyNamesTheUnitsItIsFor() {
        // Cloaking Field (Protoss): a play-area effect conditioned on a supporting Arbiter.
        List<UnitIconSet> cloaking = TechnologyFit.requiredUnits(protossTech("Cloaking Field"));
        assertEquals(List.of(UnitIconSet.of(CatalogFixtures.PROTOSS_ARBITER)), cloaking);
        // Summon Archon: an unlock that consumes High Templar.
        List<UnitIconSet> archon = TechnologyFit.requiredUnits(protossTech("Summon Archon"));
        assertEquals(List.of(UnitIconSet.of(CatalogFixtures.PROTOSS_HIGH_TEMPLAR)), archon);
        // Singularity Charge: a reinforcement card matching Dragoons.
        List<UnitIconSet> charge = TechnologyFit.requiredUnits(protossTech("Singularity Charge"));
        assertEquals(List.of(UnitIconSet.of(CatalogFixtures.PROTOSS_DRAGOON)), charge);
        // Observers: pays gas for a battle-wide Detector — nothing to field first.
        assertTrue(TechnologyFit.requiredUnits(protossTech("Observers")).isEmpty());
        // Shield Battery matches any unit.
        CardDef.TechnologyCard battery = protossTech("Shield Battery");
        assertTrue(battery.outcome() instanceof TechnologyOutcome.JoinsCombatDeckAsReinforcement);
        assertEquals(List.of(UnitIconSet.any()), TechnologyFit.requiredUnits(battery));
    }

    /**
     * At real Research positions, no technology for units the seat can neither field nor build
     * outranks one for units it fields; the test asserts it met both kinds at least once.
     */
    @Test
    void anUnreachableTechnologyNeverOutranksAFieldedOne() {
        int positionsWithBoth = 0;
        for (long s = 1; s <= 12; s++) {
            final long seed = s;
            for (Map.Entry<PlayerId, Decision> e : researchDecisions(seed).entrySet()) {
                Decision d = e.getValue();
                double bestUnreachable = Double.NEGATIVE_INFINITY;
                double worstFielded = Double.POSITIVE_INFINITY;
                for (Candidate c : d.candidates()) {
                    TechnologyFit fit = fits.get(c.command());
                    if (fit == TechnologyFit.UNREACHABLE) {
                        bestUnreachable = Math.max(bestUnreachable, c.score());
                    } else if (fit == TechnologyFit.FIELDED) {
                        worstFielded = Math.min(worstFielded, c.score());
                    }
                }
                if (bestUnreachable > Double.NEGATIVE_INFINITY && worstFielded < Double.POSITIVE_INFINITY) {
                    positionsWithBoth++;
                    assertTrue(bestUnreachable < worstFielded,
                            () -> "seed " + seed + " " + e.getKey() + ": " + d.candidates());
                }
            }
        }
        assertTrue(positionsWithBoth > 0, "no Research position offered both kinds — the test proves nothing");
    }

    private final Map<Command, TechnologyFit> fits = new java.util.HashMap<>();

    /** The reflex Research decision of every seat's first technology purchase in {@code seed}'s game. */
    private Map<PlayerId, Decision> researchDecisions(long seed) {
        Map<PlayerId, Decision> out = new java.util.HashMap<>();
        List<PlayerId> pending = new ArrayList<>(List.of(Games.P1, Games.P2));
        try {
            Games.playUntil(seed, false, s -> false, 2500, (state, seat, input, memory, decision) -> {
                if (!pending.contains(seat) || !Games.topIs(state, Frame.ResearchFrame.class)
                        || input.legal().stream().noneMatch(c -> c instanceof Command.PurchaseTechnology)) {
                    return;
                }
                pending.remove(seat);
                Board b = new Board(input.view(), Games.CATALOG);
                Situation s = new Situation(DecisionRouter.classify(input.view(), input.legal()), input, memory, b,
                        PolicyProfile.DEFAULT, DecisionRng.of(seed, seat, input.seq()));
                Decision d = new ResearchPolicy().decide(s).orElseThrow();
                for (Candidate c : d.candidates()) {
                    if (c.command() instanceof Command.PurchaseTechnology p) {
                        for (CardId id : b.mine().technologyDeck()) {
                            if (b.catalog().cards().get(id) instanceof CardDef.TechnologyCard t && t.techName().equals(p.techName())) {
                                fits.put(c.command(), TechnologyFit.of(b, t));
                                break;
                            }
                        }
                    }
                }
                out.put(seat, d);
            });
        } catch (IllegalStateException stalled) {
            if (!stalled.getMessage().startsWith("stalled at")) {
                throw stalled;
            }
        }
        return out;
    }
}
