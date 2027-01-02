package ai.brain.reflex;

import engine.command.Command;
import engine.command.EventCardResolution;
import engine.state.EventCardId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The reflex layer's exhaustive knowledge of every {@link Command} kind: which are mechanical
 * (confirm/pass/decline), which undo a previous step, which destroy our own material, and which
 * act. The switch is exhaustive on purpose — a new engine command kind fails compilation here and
 * gets a classification before the bot ever meets it (docs/architecture.md §6.3).
 */
public final class CommandKinds {

    /** Coarse preference classes, best to worst for a bot that has no better idea. */
    public enum Preference {
        /** A real choice that advances the game. */
        ACT,
        /** Confirms a completed arrangement/assignment/placement. */
        CONFIRM,
        /** Ends an optional sub-step. */
        PASS,
        /** Declines an optional reaction or offer. */
        DECLINE,
        /** Reverses an earlier choice inside the same step. */
        UNDO,
        /** Voluntarily destroys own material. */
        DESTROY
    }

    private CommandKinds() {
    }

    /**
     * What a bot chooses among: nothing that destroys its own pieces for nothing ({@code
     * UNIT-BG-070}), and no hero or Event card units in the place of its own units ({@code
     * HERO-BW-050}, {@code UNIT-BG-090}) where they can come without that.
     */
    public static List<Command> choices(List<Command> legal) {
        Set<Object> free = new HashSet<>();
        legal.stream().filter(c -> !costsOwnUnits(c)).forEach(c -> free.add(gain(c)));
        return legal.stream().filter(c -> preferenceOf(c) != Preference.DESTROY && !(costsOwnUnits(c) && free.contains(gain(c)))).toList();
    }

    /**
     * Whether a seat with these commands has to wait for somebody else: it has no choice, or only an
     * Event card for the order it revealed while another player may still react to that. The card
     * can be used when the order can be executed.
     */
    public static boolean waits(List<Command> legal) {
        return choices(legal).stream().allMatch(c -> c instanceof Command.UseDoubleTime || c instanceof Command.UseDesperateMeasures);
    }

    private static boolean costsOwnUnits(Command command) {
        return switch (command) {
            case Command.PlaceHero h -> h.destroyedForFigure().isPresent();
            case Command.RespawnHero h -> h.destroyedForFigure().isPresent();
            case Command.PlayEventCard p -> costsOwnUnits(p.resolutions());
            case Command.ResolveDrawnEventCard r -> costsOwnUnits(r.resolutions());
            default -> false;
        };
    }

    private static boolean costsOwnUnits(Map<EventCardId, EventCardResolution> resolutions) {
        return resolutions.values().stream().anyMatch(r -> r instanceof EventCardResolution.GainUnitsChoice g && !g.destroyed().isEmpty());
    }

    /** What the command is for, wherever the units go: the kind of command, and the Event cards played. */
    private static Object gain(Command command) {
        return switch (command) {
            case Command.PlayEventCard p -> List.of(Command.PlayEventCard.class, p.cards());
            case Command.ResolveDrawnEventCard r -> List.of(Command.ResolveDrawnEventCard.class, r.card());
            default -> command.getClass();
        };
    }

    public static Preference preferenceOf(Command command) {
        return switch (command) {
            case Command.ConfirmArrangement c -> Preference.CONFIRM;
            case Command.ConfirmSupport c -> Preference.CONFIRM;
            case Command.ConfirmCardPlacement c -> Preference.CONFIRM;

            case Command.PassBuildStep c -> Preference.PASS;
            case Command.PassMobilizeStep c -> Preference.PASS;
            case Command.PassResearchStep c -> Preference.PASS;
            case Command.PassStartOfBattleAbilities c -> Preference.PASS;
            case Command.PassDefendMoveUnits c -> Preference.PASS;

            case Command.DeclineOrderRevealReaction c -> Preference.DECLINE;
            case Command.DeclineWarpGateRelocation c -> Preference.DECLINE;
            case Command.DeclineHeroRespawn c -> Preference.DECLINE;
            case Command.DeclineHeroRetaliation c -> Preference.DECLINE;
            case Command.DeclineFreeHeroTechnology c -> Preference.DECLINE;
            case Command.DeclineEventCards c -> Preference.DECLINE;
            case Command.DeclineStrategyChoice c -> Preference.DECLINE;
            case Command.DeclineBasePlacement c -> Preference.DECLINE;
            case Command.DeclineInfestCommandCenterSwap c -> Preference.DECLINE;
            case Command.DeclineCloakWithdrawal c -> Preference.DECLINE;
            case Command.DeclineRecharge c -> Preference.DECLINE;
            case Command.DeclinePreemptiveAction c -> Preference.DECLINE;
            case Command.DeclineUnexpectedAction c -> Preference.DECLINE;
            case Command.DeclineOrderStackRotation c -> Preference.DECLINE;
            case Command.DeclineBonusOrderPlacement c -> Preference.DECLINE;

            case Command.UnpairSkirmish c -> Preference.UNDO;
            case Command.UnassignSupport c -> Preference.UNDO;
            case Command.UnplaceCombatCard c -> Preference.UNDO;

            case Command.DestroyUnit c -> Preference.DESTROY;
            case Command.DestroyBase c -> Preference.DESTROY;
            case Command.DestroyTransport c -> Preference.DESTROY;
            case Command.Forfeit c -> Preference.DESTROY;
            case Command.Undo _ -> Preference.DESTROY;
            case Command.MoveFactionChoice _ -> Preference.DESTROY;

            case Command.ChooseFaction c -> Preference.ACT;
            case Command.ChooseLeadershipCard c -> Preference.ACT;
            case Command.UseSubtlePlanning c -> Preference.ACT;
            case Command.PlaceOrder c -> Preference.ACT;
            case Command.RevealOrder c -> Preference.ACT;
            case Command.ExecuteOrder c -> Preference.ACT;
            case Command.TakeEventCardOption c -> Preference.ACT;
            case Command.UseMaelstromReaction c -> Preference.ACT;
            case Command.MoveUnit c -> Preference.ACT;
            case Command.MoveUnitsFromLeadershipCard c -> Preference.ACT;
            case Command.UseConclaveFleetReaction c -> Preference.ACT;
            case Command.PlaceInstallation c -> Preference.ACT;
            case Command.UseWarpGateRelocation c -> Preference.ACT;
            case Command.PlaceHero c -> Preference.ACT;
            case Command.RespawnHero c -> Preference.ACT;
            case Command.ChooseHeroRetaliationTarget c -> Preference.ACT;
            case Command.ResearchFreeHeroTechnology c -> Preference.ACT;
            case Command.SearchCombatDeck c -> Preference.ACT;
            case Command.TransportUnit c -> Preference.ACT;
            case Command.LiftBase c -> Preference.ACT;
            case Command.UseDefendOrder c -> Preference.ACT;
            case Command.MoveUnitForDefend c -> Preference.ACT;
            case Command.TransportUnitForDefend c -> Preference.ACT;
            case Command.BuildWorkers c -> Preference.ACT;
            case Command.BuildTransport c -> Preference.ACT;
            case Command.BuildUnit c -> Preference.ACT;
            case Command.BuildUnitOntoLeadershipCard c -> Preference.ACT;
            case Command.BuildBase c -> Preference.ACT;
            case Command.PurchaseBuildingOrModule c -> Preference.ACT;
            case Command.DrawResearchCombatCards c -> Preference.ACT;
            case Command.PurchaseTechnology c -> Preference.ACT;
            case Command.PlayEventCard c -> Preference.ACT;
            case Command.ResolveDrawnEventCard c -> Preference.ACT;
            case Command.UseIndustrialStrategy c -> Preference.ACT;
            case Command.UseProgressiveStrategy c -> Preference.ACT;
            case Command.UseSpecializedStrategy c -> Preference.ACT;
            case Command.UseAdaptiveStrategy c -> Preference.ACT;
            case Command.ChooseAdaptiveStrategyCard c -> Preference.ACT;
            case Command.DiscardCombatCards c -> Preference.ACT;
            case Command.ChooseRegroupingResourceTokens c -> Preference.ACT;
            case Command.UndepleteResourceCards c -> Preference.ACT;
            case Command.ExecuteOrderRemovingToken c -> Preference.ACT;
            case Command.ChooseScenarioEventCards c -> Preference.ACT;
            case Command.PickUpScenarioItem c -> Preference.ACT;
            case Command.RepairBunker c -> Preference.ACT;
            case Command.TakeOwedResourceTokens c -> Preference.ACT;
            case Command.PlacePlanet c -> Preference.ACT;
            case Command.PlaceBase c -> Preference.ACT;
            case Command.PlaceZAxisRoute c -> Preference.ACT;
            case Command.PlaceStartingForces c -> Preference.ACT;
            case Command.PairSkirmish c -> Preference.ACT;
            case Command.AssignSupport c -> Preference.ACT;
            case Command.UseDefensiveModule c -> Preference.ACT;
            case Command.PlaceStandardCard c -> Preference.ACT;
            case Command.PlaceReinforcementCard c -> Preference.ACT;
            case Command.PlaceCombatCardFromDeck c -> Preference.ACT;
            case Command.ResolveSkirmish c -> Preference.ACT;
            case Command.ChooseSkirmishTarget c -> Preference.ACT;
            case Command.Retreat c -> Preference.ACT;
            case Command.DestroyExcessUnits c -> Preference.ACT;
            case Command.UseInfestCommandCenterSwap c -> Preference.ACT;
            case Command.ChooseEndOfDestroyUnitsCasualty c -> Preference.ACT;
            case Command.ChooseCollateralDamageTarget c -> Preference.ACT;
            case Command.ChooseForcedDestroyTarget c -> Preference.ACT;
            case Command.WithdrawCloakedUnit c -> Preference.ACT;
            case Command.UseRecharge c -> Preference.ACT;
            case Command.UseStartOfBattleAbility c -> Preference.ACT;
            case Command.ChooseStartOfBattleForcedDestroyTarget c -> Preference.ACT;
            case Command.UseConsume c -> Preference.ACT;
            case Command.UseEventCardStartOfBattleAbility c -> Preference.ACT;
            case Command.UseGuardToken c -> Preference.ACT;
            case Command.UseHeroStartOfBattleAbility c -> Preference.ACT;
            case Command.UseRetreatEventCard c -> Preference.ACT;
            case Command.UseRecall c -> Preference.ACT;
            case Command.ChooseSplashCasualty c -> Preference.ACT;
            case Command.ChooseSpecialResearchCapability c -> Preference.ACT;
            case Command.UsePreemptiveAction c -> Preference.ACT;
            case Command.UseUnexpectedAction c -> Preference.ACT;
            case Command.UseDoubleTime c -> Preference.ACT;
            case Command.UseDesperateMeasures c -> Preference.ACT;
            case Command.RotateOrderStack c -> Preference.ACT;
            case Command.BuildFreeWorker c -> Preference.ACT;
            case Command.BuildFreeTransport c -> Preference.ACT;
            case Command.PlaceConquestPointToken c -> Preference.ACT;
            case Command.PlaceFreeLeadershipUnit c -> Preference.ACT;
            case Command.ChoosePsiDisruptorPlanet c -> Preference.ACT;
            case Command.RetreatFromPsiDisruptor c -> Preference.ACT;
            case Command.UseReturnToAiur c -> Preference.ACT;
            case Command.UseUltimateSacrifice c -> Preference.ACT;
        };
    }

    /** Confirm / pass / decline / undo: kinds a bot may always fall back to without harm. */
    public static boolean isMechanical(Class<? extends Command> kind) {
        Preference p = preferenceOfKind(kind);
        return p == Preference.CONFIRM || p == Preference.PASS || p == Preference.DECLINE || p == Preference.UNDO;
    }

    public static boolean isVoluntaryDestruction(Class<? extends Command> kind) {
        return preferenceOfKind(kind) == Preference.DESTROY;
    }

    /** Preference by kind, for the router, which works on kinds rather than instances. */
    public static Preference preferenceOfKind(Class<? extends Command> kind) {
        return KIND_TABLE.computeIfAbsent(kind, CommandKinds::classify);
    }

    private static final java.util.concurrent.ConcurrentHashMap<Class<? extends Command>, Preference> KIND_TABLE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static Preference classify(Class<? extends Command> kind) {
        String n = kind.getSimpleName();
        if (n.startsWith("Confirm")) {
            return Preference.CONFIRM;
        }
        if (n.startsWith("Pass")) {
            return Preference.PASS;
        }
        if (n.startsWith("Decline")) {
            return Preference.DECLINE;
        }
        if (n.startsWith("Unpair") || n.startsWith("Unassign") || n.startsWith("Unplace")) {
            return Preference.UNDO;
        }
        if (n.startsWith("Destroy")) {
            return Preference.DESTROY;
        }
        return Preference.ACT;
    }
}
