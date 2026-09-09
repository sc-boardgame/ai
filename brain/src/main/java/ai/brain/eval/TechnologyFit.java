package ai.brain.eval;

import ai.brain.board.Board;
import engine.catalog.Ability;
import engine.catalog.CardDef;
import engine.catalog.TechRequiredUnitUnlock;
import engine.catalog.TechnologyOutcome;
import engine.catalog.UnitDef;
import engine.catalog.UnitDefId;
import engine.catalog.UnitIconSet;
import engine.query.UnitQuery;
import engine.state.Unit;
import java.util.ArrayList;
import java.util.List;

/**
 * How far a technology is from doing anything for the seat that would buy it. A Technology card
 * names the units it is for: the icons a Combat-deck card matches ({@code CBT-BG-*} — a standard
 * or reinforcement card that matches none of the units in a skirmish is a dead draw), the unit a
 * play-area ability needs on the board (Cloaking Field's supporting Arbiter, Recall's Arbiter,
 * Maelstrom's Dark Archon, Charon Boosters' Goliath), or the units an unlock consumes (Summon
 * Archon's two High Templar).
 * The seat either fields such a unit now, could build one ({@code UNIT-BG-040}, {@code
 * BLG-BG-070}), or has neither — a Protoss seat with Zealots, Dragoons and a Gateway buying
 * Cloaking Field is paying for a card that cannot matter until it has a Stargate and an Arbiter
 * (ui-browser#71). A technology naming no unit at all is fit for anyone.
 */
public enum TechnologyFit {
    /** The seat has a matching unit on the board, or the technology is unconditional. */
    FIELDED,
    /** No matching unit yet, but the seat may build one now. */
    BUILDABLE,
    /** The seat can neither field nor build any unit the technology is for. */
    UNREACHABLE;

    /** The unit sets the technology is for; empty when it is unconditional. */
    public static List<UnitIconSet> requiredUnits(CardDef.TechnologyCard tech) {
        List<UnitIconSet> out = new ArrayList<>();
        switch (tech.outcome()) {
            case TechnologyOutcome.JoinsCombatDeckAsStandard st -> {
                out.add(st.matchingUnits());
                abilityRequirements(st.abilities(), out);
            }
            case TechnologyOutcome.JoinsCombatDeckAsReinforcement re -> {
                out.add(re.matchingUnits());
                abilityRequirements(re.abilities(), out);
            }
            case TechnologyOutcome.PermanentPlayAreaEffect effect -> {
                abilityRequirements(effect.abilities(), out);
                for (TechRequiredUnitUnlock unlock : effect.unlock()) {
                    out.add(UnitIconSet.of(unlock.destroys()));
                }
            }
        }
        return out;
    }

    private static void abilityRequirements(List<Ability> abilities, List<UnitIconSet> out) {
        for (Ability a : abilities) {
            switch (a) {
                case Ability.GrantsCloakingIfSupportingUnitPresent c -> out.add(UnitIconSet.of(c.requiredSupportingUnit()));
                case Ability.GrantsCloaking c -> out.add(c.targets());
                case Ability.GrantsDetectorIfUnitPresent d -> out.add(d.requiredUnit());
                case Ability.ForcesOpponentCardsFaceUpIfUnitPresent f -> out.add(f.requiredUnit());
                case Ability.DestroyForCombatCards d -> out.add(d.requiredUnitPresent());
                case Ability.DrawsCombatCardsIfUnitPresent d -> out.add(d.requiredUnitPresent());
                case Ability.RecallsOneUnit r -> out.add(UnitIconSet.of(r.destinationRequiresUnit()));
                case Ability.BlocksOpposingMobilizeIntoOwnUnitAreas m -> out.add(UnitIconSet.of(m.requiredUnit()));
                case Ability.OffersEndOfBattleInstallationSwap o -> out.add(UnitIconSet.of(o.requiredUnit()));
                // Charon Boosters: "if you are the defender and have a Goliath in the battle" — the
                // unit the ability's owner must field is its {@code requiredOwnUnitPresent}; the
                // {@code predicate} names the opponent's units and says nothing about ours.
                case Ability.ForcesOpponentToDestroyMatchingUnit f -> {
                    if (!f.requiredOwnUnitPresent().equals(UnitIconSet.any())) {
                        out.add(f.requiredOwnUnitPresent());
                    }
                }
                default -> { }
            }
        }
    }

    /** The fit of {@code tech} for the viewer of {@code b}. */
    public static TechnologyFit of(Board b, CardDef.TechnologyCard tech) {
        List<UnitIconSet> required = requiredUnits(tech);
        if (required.isEmpty()) {
            return FIELDED;
        }
        for (Unit u : b.state().units().values()) {
            if (!UnitQuery.controllerOf(u).equals(b.me()) || u.inArea().isEmpty()) {
                continue;
            }
            UnitDef def = b.def(u.id());
            for (UnitIconSet icons : required) {
                if (icons.matches(def, u)) {
                    return FIELDED;
                }
            }
        }
        var race = b.faction(b.me()).race();
        for (UnitDefId type : b.catalog().units().keySet()) {
            UnitDef def = b.def(type);
            if (def.race() != race || !b.canBuildUnitType(b.me(), type)) {
                continue;
            }
            for (UnitIconSet icons : required) {
                if (icons.matches(def, null)) {
                    return BUILDABLE;
                }
            }
        }
        return UNREACHABLE;
    }
}
