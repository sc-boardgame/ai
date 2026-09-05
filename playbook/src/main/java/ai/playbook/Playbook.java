package ai.playbook;

import static ai.playbook.Play.OrderSpec.of;
import static ai.playbook.Play.Timing.ANY;
import static ai.playbook.Play.Timing.EARLY;
import static ai.playbook.Play.Timing.LATE;
import static ai.playbook.Play.Where.TARGET;

import engine.rules.RuleId;
import engine.state.OrderType;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The initial base-game playbook (docs/architecture.md §5.13, table "The initial playbook"). */
public final class Playbook {

    public static final Play EXPAND_FOUND_BASE = new Play("EXPAND_FOUND_BASE",
            "Build placed first (bottom), Mobilize on top: units arrive, then the Build's third sub-step founds a base.",
            List.of(new Play.OrderSpec(OrderType.BUILD, TARGET, EARLY, 1), of(OrderType.MOBILIZE, TARGET, LATE)),
            List.of(RuleId.PLAN_BG_080, RuleId.BLD_BG_020, RuleId.BLD_BG_060, RuleId.BLD_BG_070, RuleId.BLD_BG_120,
                    RuleId.BLD_BG_130, RuleId.BLD_BG_140, RuleId.MOB_BG_040, RuleId.MOB_BG_070));

    /** Units are already on the planet: only the Build is needed. */
    public static final Play FOUND_BASE = new Play("FOUND_BASE",
            "Our units already stand on a planet with no base of ours: a Build founds one.",
            List.of(of(OrderType.BUILD, TARGET, ANY)),
            List.of(RuleId.BLD_BG_020, RuleId.BLD_BG_060, RuleId.BLD_BG_120, RuleId.BLD_BG_130));

    public static final Play CLAIM_AREAS = new Play("CLAIM_AREAS",
            "Mobilize on a planet we hold with empty areas of value: spread units to control them.",
            List.of(of(OrderType.MOBILIZE, TARGET, ANY)),
            List.of(RuleId.CORE_BG_030, RuleId.MOB_BG_030, RuleId.REGR_BG_110));

    public static final Play REINFORCE = new Play("REINFORCE",
            "Mobilize onto a threatened planet we hold, bringing units in over our transport.",
            List.of(of(OrderType.MOBILIZE, TARGET, ANY)),
            List.of(RuleId.MOB_BG_040, RuleId.MOB_BG_070, RuleId.REGR_BG_020));

    public static final Play ASSAULT = new Play("ASSAULT",
            "Mobilize late on the enemy's planet with a force that outnumbers the defenders.",
            List.of(of(OrderType.MOBILIZE, TARGET, LATE)),
            List.of(RuleId.MOB_BG_060, RuleId.MOB_BG_090, RuleId.BTL_BG_040, RuleId.CBT_BG_010));

    public static final Play BLOCK = new Play("BLOCK",
            "Our order placed late on top of an opponent's stack where we have a base, delaying theirs at no cost.",
            List.of(of(OrderType.BUILD, TARGET, LATE)),
            List.of(RuleId.PLAN_BG_040, RuleId.PLAN_BG_080, RuleId.EXEC_BG_070));

    public static final Play TECH_UP = new Play("TECH_UP",
            "Research on a base planet: an Event card, three Combat cards and a technology.",
            List.of(of(OrderType.RESEARCH, TARGET, ANY)),
            List.of(RuleId.RCH_BG_010, RuleId.RCH_BG_020, RuleId.RCH_BG_040, RuleId.RCH_BG_050));

    public static final Play ECONOMY_TURN = new Play("ECONOMY_TURN",
            "Build on a base planet: units, workers, a building or module.",
            List.of(of(OrderType.BUILD, TARGET, ANY)),
            List.of(RuleId.BLD_BG_020, RuleId.BLD_BG_080, RuleId.BLD_BG_110, RuleId.BLD_BG_150));

    public static final Play EVACUATE = new Play("EVACUATE",
            "Mobilize on a friendly planet next to an outnumbered force, pulling it back over our transport.",
            List.of(of(OrderType.MOBILIZE, TARGET, EARLY)),
            List.of(RuleId.MOB_BG_040, RuleId.MOB_BG_070, RuleId.BTL_BG_300));

    public static final List<Play> ALL = List.of(EXPAND_FOUND_BASE, FOUND_BASE, CLAIM_AREAS, REINFORCE, ASSAULT, BLOCK,
            TECH_UP, ECONOMY_TURN, EVACUATE);

    private static final Map<String, Play> BY_NAME = ALL.stream().collect(Collectors.toMap(Play::name, Function.identity()));

    private Playbook() {
    }

    public static Optional<Play> byName(String name) {
        return Optional.ofNullable(BY_NAME.get(name));
    }
}
