package ai.brain.router;

import ai.brain.reflex.CommandKinds;
import engine.command.Command;
import engine.state.Frame;
import engine.view.PlayerView;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Pure function of {@code (PlayerView, offered commands)} → {@link DecisionContext}
 * (docs/architecture.md §5.3). Reads the top of {@code flow.stack()} and the offered kinds; never
 * events. The switch over {@link Frame} is exhaustive so a new frame kind fails compilation here.
 */
public final class DecisionRouter {

    private DecisionRouter() {
    }

    /** The Stage III Leadership cards' own Regrouping decisions (BW11, {@code LEAD-BW-050}). */
    private static final List<Class<? extends Command>> LEADERSHIP_EFFECT_KINDS = List.of(
            Command.PlaceConquestPointToken.class, Command.PlaceFreeLeadershipUnit.class,
            Command.ChoosePsiDisruptorPlanet.class, Command.RetreatFromPsiDisruptor.class,
            Command.UseReturnToAiur.class, Command.UseUltimateSacrifice.class);

    public static DecisionContext classify(PlayerView view, List<Command> offered) {
        Set<Class<? extends Command>> kinds = new LinkedHashSet<>();
        for (Command c : offered) {
            kinds.add(c.getClass().asSubclass(Command.class));
        }
        Optional<Frame> top = view.state().flow().stack().isEmpty()
                ? Optional.empty() : Optional.of(view.state().flow().stack().get(0));
        Cluster cluster = clusterOf(top, kinds, offered.size());
        return new DecisionContext(cluster, top, Set.copyOf(kinds));
    }

    private static Cluster clusterOf(Optional<Frame> top, Set<Class<? extends Command>> kinds, int count) {
        if (count == 1) {
            return Cluster.SINGLE_CANDIDATE;
        }
        // Situations recognised by kind regardless of frame: voluntary destruction and the cross-phase
        // reactions are offered inside other clusters and must not swallow them, so they only win when
        // nothing else is offered.
        if (kinds.stream().allMatch(CommandKinds::isMechanical)) {
            return Cluster.MECHANICAL;
        }
        if (kinds.contains(Command.DiscardCombatCards.class)) {
            return Cluster.DISCARD_TO_HAND_LIMIT;
        }
        if (kinds.contains(Command.PlayEventCard.class) || kinds.contains(Command.ResolveDrawnEventCard.class)) {
            return Cluster.REGROUPING_PLAY_EVENT_CARD;
        }
        if (kinds.contains(Command.ChooseLeadershipCard.class)) {
            return top.filter(Frame.SetupFrame.class::isInstance).isPresent()
                    ? Cluster.SETUP_CHOOSE_LEADERSHIP : Cluster.REGROUPING_LEADERSHIP;
        }
        Cluster byFrame = top.map(f -> byFrame(f, kinds)).orElse(Cluster.UNKNOWN);
        if (byFrame != Cluster.UNKNOWN) {
            return byFrame;
        }
        if (kinds.stream().allMatch(CommandKinds::isVoluntaryDestruction)) {
            return Cluster.VOLUNTARY_DESTRUCTION;
        }
        return Cluster.UNKNOWN;
    }

    private static Cluster byFrame(Frame top, Set<Class<? extends Command>> kinds) {
        return switch (top) {
            case Frame.SetupFrame setup -> setupCluster(kinds);
            case Frame.PlanningFrame planning -> {
                if (kinds.contains(Command.PlaceOrder.class)) {
                    yield Cluster.PLANNING_PLACE_ORDER;
                }
                if (kinds.contains(Command.UseDefendOrder.class)) {
                    yield Cluster.PLANNING_DEFEND_ORDER;
                }
                if (kinds.contains(Command.UsePreemptiveAction.class) || kinds.contains(Command.UseUnexpectedAction.class)
                        || kinds.contains(Command.RotateOrderStack.class)) {
                    yield Cluster.PLANNING_CLOSE_CHOICE;
                }
                yield Cluster.UNKNOWN;
            }
            case Frame.DefendFrame defend -> Cluster.DEFEND_MOVE_UNITS;
            case Frame.ExecutionFrame execution -> {
                if (kinds.contains(Command.RevealOrder.class)) {
                    yield Cluster.EXECUTION_REVEAL;
                }
                if (kinds.contains(Command.ExecuteOrder.class) || kinds.contains(Command.TakeEventCardOption.class)
                        || kinds.contains(Command.UseDesperateMeasures.class) || kinds.contains(Command.UseDoubleTime.class)
                        || kinds.contains(Command.ExecuteOrderRemovingToken.class)) {
                    yield Cluster.EXECUTION_EXECUTE_OR_EVENT;
                }
                if (kinds.contains(Command.DeclineOrderRevealReaction.class) || kinds.contains(Command.UseMaelstromReaction.class)) {
                    yield Cluster.EXECUTION_REVEAL_REACTION;
                }
                if (kinds.contains(Command.PlaceInstallation.class)) {
                    yield Cluster.SETUP_PLACE_INSTALLATION;
                }
                yield Cluster.UNKNOWN;
            }
            case Frame.BuildFrame build -> Cluster.BUILD_PURCHASES;
            case Frame.MobilizeFrame mobilize -> Cluster.MOBILIZE_MOVE_UNITS;
            case Frame.ResearchFrame research -> Cluster.RESEARCH;
            case Frame.BattleFrame battle -> battleCluster(battle, kinds);
            case Frame.RegroupingFrame regrouping -> {
                if (kinds.contains(Command.UseIndustrialStrategy.class) || kinds.contains(Command.UseProgressiveStrategy.class)
                        || kinds.contains(Command.UseSpecializedStrategy.class) || kinds.contains(Command.DeclineStrategyChoice.class)) {
                    yield Cluster.REGROUPING_STRATEGY_CHOICE;
                }
                if (kinds.contains(Command.PlaceInstallation.class)) {
                    yield Cluster.SETUP_PLACE_INSTALLATION;
                }
                if (LEADERSHIP_EFFECT_KINDS.stream().anyMatch(kinds::contains)) {
                    yield Cluster.REGROUPING_LEADERSHIP_EFFECT;
                }
                yield Cluster.REGROUPING_CHOICE;
            }
            case Frame.HeroRetaliationFrame hero -> Cluster.HERO_RETALIATION;
            case Frame.GameOverFrame over -> Cluster.UNKNOWN;
        };
    }

    private static Cluster setupCluster(Set<Class<? extends Command>> kinds) {
        if (kinds.contains(Command.ChooseFaction.class)) {
            return Cluster.SETUP_CHOOSE_FACTION;
        }
        if (kinds.contains(Command.PlacePlanet.class)) {
            return Cluster.SETUP_PLACE_PLANET;
        }
        if (kinds.contains(Command.PlaceBase.class) || kinds.contains(Command.DeclineBasePlacement.class)) {
            return Cluster.SETUP_PLACE_BASE;
        }
        if (kinds.contains(Command.PlaceZAxisRoute.class)) {
            return Cluster.SETUP_PLACE_Z_AXIS_ROUTE;
        }
        if (kinds.contains(Command.PlaceStartingForces.class)) {
            return Cluster.SETUP_PLACE_STARTING_FORCES;
        }
        if (kinds.contains(Command.PlaceInstallation.class)) {
            return Cluster.SETUP_PLACE_INSTALLATION;
        }
        if (kinds.contains(Command.ChooseScenarioEventCards.class)) {
            return Cluster.SETUP_CHOOSE_EVENT_CARDS;
        }
        return Cluster.UNKNOWN;
    }

    private static Cluster battleCluster(Frame.BattleFrame battle, Set<Class<? extends Command>> kinds) {
        if (kinds.contains(Command.Retreat.class) || kinds.contains(Command.UseRetreatEventCard.class)) {
            return Cluster.BATTLE_RETREAT;
        }
        if (kinds.contains(Command.PairSkirmish.class) || kinds.contains(Command.ConfirmArrangement.class)) {
            return Cluster.BATTLE_ARRANGEMENT;
        }
        if (kinds.contains(Command.AssignSupport.class) || kinds.contains(Command.ConfirmSupport.class)
                || kinds.contains(Command.UseDefensiveModule.class)) {
            return Cluster.BATTLE_SUPPORT;
        }
        if (kinds.contains(Command.PlaceStandardCard.class) || kinds.contains(Command.PlaceReinforcementCard.class)
                || kinds.contains(Command.PlaceCombatCardFromDeck.class) || kinds.contains(Command.ConfirmCardPlacement.class)) {
            return Cluster.BATTLE_CARD_PLACEMENT;
        }
        if (kinds.contains(Command.ResolveSkirmish.class)) {
            return Cluster.BATTLE_RESOLVE;
        }
        return switch (battle.step()) {
            case START_OF_BATTLE_ABILITIES -> Cluster.BATTLE_START_ABILITIES;
            case PLACE_ORDER_TOKEN, DRAW_COMBAT_CARDS -> Cluster.MECHANICAL;
            case ESTABLISH_SKIRMISHES -> Cluster.BATTLE_ARRANGEMENT;
            case ASSIGN_SUPPORT -> Cluster.BATTLE_SUPPORT;
            case PLACE_COMBAT_CARDS -> Cluster.BATTLE_CARD_PLACEMENT;
            case RESOLVE_SKIRMISHES, RESOLVE_SPLASH_DAMAGE -> Cluster.BATTLE_PENDING_CHOICE;
            case RESOLVE_RETREATS -> Cluster.BATTLE_RETREAT;
        };
    }
}
