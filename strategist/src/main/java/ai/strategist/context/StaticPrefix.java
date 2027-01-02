package ai.strategist.context;

import ai.api.PlanSchema;
import engine.catalog.BuildingDef;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.EventCardDef;
import engine.catalog.Faction;
import engine.catalog.FactionSheetDef;
import engine.catalog.ModuleDef;
import engine.catalog.SpecialVictoryObjective;
import engine.catalog.TechnologyOutcome;
import engine.catalog.UnitDef;
import engine.catalog.UnitDefId;
import engine.catalog.UnitIconSet;
import engine.query.UnitDefQuery;
import engine.rules.RuleId;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.OrderType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The static, cacheable prefix of docs/architecture.md §5.6.2 (tier 1), generated per faction and
 * ruleset from the rules text and the {@link Catalog}: the rules digest, the faction sheet (units
 * with type, targeting, support, cost and the building that unlocks them; buildings; modules;
 * starting forces; the Special Victory text), the faction's Technology cards and the Combat deck's
 * composition, the Event card reference, the strategy knowledge base and
 * the output rules with the plan schema. Byte-stable: the same inputs always give
 * the same text, so the prompt cache hits from the second call on.
 */
public final class StaticPrefix {

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private StaticPrefix() {
    }

    /** The prefix for a faction and ruleset, memoized. */
    public static String forFaction(Catalog catalog, Faction faction, boolean broodWar) {
        return CACHE.computeIfAbsent(faction.name() + (broodWar ? ":bw" : ":bg"),
                k -> build(catalog, faction, broodWar, KnowledgeBase.rulesMarkdown()));
    }

    public static String build(Catalog catalog, Faction faction, boolean broodWar, String rulesMarkdown) {
        StringBuilder out = new StringBuilder();
        out.append("You are the strategist of one seat in StarCraft: The Board Game (Fantasy Flight, 2007")
                .append(broodWar ? ", with the Brood War expansion" : "").append("). You play ").append(display(faction))
                .append(". ").append(KnowledgeBase.persona(faction)).append('\n')
                .append("You plan one round at a time. Your plan is carried out exactly as written: the orders in your order, ")
                .append("the units you name to the areas you name, the purchases you list. Battles, cards and payments are ")
                .append("handled for you.\n\n");
        out.append(RulesDigest.extract(rulesMarkdown, broodWar)).append('\n');
        factionSheet(out, catalog, faction, broodWar);
        technology(out, catalog, faction, broodWar);
        eventCards(out, catalog);
        out.append("# Strategy guide\n\n").append(KnowledgeBase.general()).append('\n');
        out.append(KnowledgeBase.faction(faction)).append('\n');
        outputRules(out, broodWar);
        return out.toString();
    }

    static String display(Faction faction) {
        return switch (faction) {
            case OVERMIND -> "the Overmind (Zerg)";
            case KERRIGAN -> "Kerrigan (Zerg)";
            case RAYNOR -> "Jim Raynor (Terran)";
            case MENGSK -> "Arcturus Mengsk (Terran)";
            case TASSADAR -> "Tassadar (Protoss)";
            case ALDARIS -> "Aldaris (Protoss)";
        };
    }

    static void factionSheet(StringBuilder out, Catalog catalog, Faction faction, boolean broodWar) {
        FactionSheetDef sheet = (broodWar ? catalog.broodWarFactionSheets() : catalog.factionSheets()).get(faction);
        out.append("# Faction sheet: ").append(display(faction)).append("\n\n");
        out.append("Order tokens per type: ");
        for (OrderType t : List.of(OrderType.BUILD, OrderType.MOBILIZE, OrderType.RESEARCH)) {
            out.append(t.name().toLowerCase()).append(' ').append(sheet.normalOrderTokenCounts().getOrDefault(t, 0))
                    .append('+').append(sheet.specialOrderTokenCounts().getOrDefault(t, 0)).append(" special; ");
        }
        out.append("hand limit ").append(sheet.combatCardHandLimit()).append("; module spaces ").append(sheet.moduleSpaceLimit())
                .append("; starting workers ").append(sheet.startingWorkers()).append(", transports ").append(sheet.startingTransports());
        if (broodWar) {
            out.append("; Defend order tokens ").append(sheet.defendOrderTokenCount());
        }
        out.append(".\n");
        Map<String, Integer> starting = new TreeMap<>();
        for (UnitDefId u : sheet.startingUnits()) {
            starting.merge(UnitDefQuery.of(catalog, broodWar, u).printedName(), 1, Integer::sum);
        }
        out.append("Starting units: ");
        starting.forEach((n, c) -> out.append(c).append("x ").append(n).append(", "));
        out.setLength(out.length() - 2);
        out.append(".\n");
        SpecialVictoryObjective objective = catalog.specialVictoryObjectives().get(faction);
        if (objective != null) {
            out.append("Special victory (").append(RuleId.WIN_BG_040.name().replace('_', '-')).append(", Stage III only ")
                    .append(RuleId.WIN_BG_060.name().replace('_', '-')).append("): ").append(objectiveText(objective)).append("\n\n");
        } else {
            // Aldaris: no Stage III objective; the exception rules change everyone's victory instead.
            out.append("Special objective (").append(RuleId.WIN_BG_110.name().replace('_', '-')).append(", ")
                    .append(RuleId.WIN_BG_120.name().replace('_', '-')).append("): every other player needs 20 conquest points ")
                    .append("for a Normal Victory while you need 15, and only you can win by the End-game.\n\n");
        }

        Map<UnitDefId, String> unlockedBy = new LinkedHashMap<>();
        List<BuildingDef> buildings = catalog.buildings().values().stream()
                .filter(b -> b.race() == faction.race() && available(b.availability(), broodWar))
                .sorted(Comparator.comparingInt(BuildingDef::level).thenComparing(b -> b.id().key()))
                .toList();
        for (BuildingDef b : buildings) {
            for (UnitDefId u : b.unlocksUnits()) {
                unlockedBy.putIfAbsent(u, b.printedName() + " (level " + b.level() + ")");
            }
        }
        out.append("## Units (cost minerals/gas; G = targets ground, F = targets flying; support = support value)\n");
        List<UnitDef> units = catalog.units().keySet().stream()
                .map(id -> UnitDefQuery.of(catalog, broodWar, id))
                .filter(u -> u.race() == faction.race() && available(u.availability(), broodWar))
                .sorted(Comparator.comparingInt((UnitDef u) -> u.cost().mineral() + u.cost().gas()).thenComparing(UnitDef::printedName))
                .toList();
        for (UnitDef u : units) {
            out.append("- ").append(u.printedName()).append(" [").append(u.id().key()).append("]: ")
                    .append(u.type().name().toLowerCase()).append(", cost ").append(u.cost().mineral()).append('/').append(u.cost().gas())
                    .append(", targets ").append(u.canTargetGround() ? "G" : "").append(u.canTargetFlying() ? "F" : "")
                    .append(u.assist() ? ", assist (never front line)" : "")
                    .append(", support ").append(u.supportValue())
                    .append(", ").append(u.componentCount()).append(" pieces");
            String unlock = unlockedBy.get(u.id());
            if (unlock != null) {
                out.append(", needs ").append(unlock);
            }
            for (var a : u.abilities()) {
                out.append(", ").append(a.getClass().getSimpleName());
            }
            out.append('\n');
        }
        out.append("\n## Buildings (level, cost, unlocks)\n");
        for (BuildingDef b : buildings) {
            out.append("- ").append(b.printedName()).append(": level ").append(b.level()).append(", cost ")
                    .append(b.cost().mineral()).append('/').append(b.cost().gas()).append(", ").append(b.track().name().toLowerCase())
                    .append(" track, unlocks ");
            for (UnitDefId u : b.unlocksUnits()) {
                out.append(UnitDefQuery.of(catalog, broodWar, u).printedName()).append(' ');
            }
            out.append('\n');
        }
        out.append("\n## Modules (cost)\n");
        for (ModuleDef m : catalog.modules().values().stream()
                .filter(m -> m.id().race() == faction.race() && available(m.availability(), broodWar))
                .sorted(Comparator.comparing(m -> m.id().type().name())).toList()) {
            out.append("- ").append(m.id().type().name().replace('_', ' ').toLowerCase()).append(": cost ")
                    .append(m.cost().mineral()).append('/').append(m.cost().gas()).append('\n');
        }
        out.append("\nBase cost ").append(cost(catalog.bases().get(faction.race()).cost()))
                .append("; worker cost ").append(cost(catalog.workers().get(faction.race()).cost()))
                .append("; transport cost ").append(cost(catalog.transports().get(faction.race()).cost())).append(".\n\n");
    }

    private static String cost(engine.catalog.Cost c) {
        return c.mineral() + "/" + c.gas();
    }

    static String objectiveText(SpecialVictoryObjective objective) {
        return switch (objective) {
            case SpecialVictoryObjective.AreasControlledAtLeast a -> "control at least " + a.count() + " "
                    + (a.areaKind() == SpecialVictoryObjective.AreaKind.RESOURCE ? "resource (mineral or gas)" : "conquest-point")
                    + " areas.";
            case SpecialVictoryObjective.BasesOnDistinctPlanetsAtLeast b -> "have a base on at least " + b.count() + " different planets.";
            case SpecialVictoryObjective.FullyControlsDistinctPlanetsAtLeast f -> "control every area on " + f.count() + " different planets.";
            case SpecialVictoryObjective.ControlsMoreAreasThanEveryOpponent c -> "control more areas than each opponent.";
        };
    }

    static void technology(StringBuilder out, Catalog catalog, Faction faction, boolean broodWar) {
        out.append("# Technology cards (name: cost minerals/gas, copies — effect)\n");
        Map<String, List<CardDef.TechnologyCard>> byName = new TreeMap<>();
        Map<String, Integer> standards = new TreeMap<>();
        int reinforcements = 0;
        int total = 0;
        for (CardId id : catalog.factionCardPool().get(faction)) {
            CardDef def = catalog.cards().get(id);
            if (!available(def.availability(), broodWar)) {
                continue;
            }
            switch (def) {
                case CardDef.TechnologyCard t -> byName.computeIfAbsent(t.techName(), k -> new ArrayList<>()).add(t);
                case CardDef.CombatCard.Standard s -> {
                    total++;
                    standards.merge(icons(s.matchingUnits(), catalog, broodWar) + " " + s.majorAttack() + "/" + s.majorHealth()
                            + " (minor " + s.minorAttack() + "/" + s.minorHealth() + ")", 1, Integer::sum);
                }
                case CardDef.CombatCard.Reinforcement r -> {
                    total++;
                    reinforcements++;
                }
            }
        }
        for (var e : byName.entrySet()) {
            CardDef.TechnologyCard t = e.getValue().get(0);
            out.append("- ").append(e.getKey()).append(": ").append(t.cost().mineral()).append('/').append(t.cost().gas())
                    .append(", ").append(e.getValue().size()).append(" copies — ").append(outcome(t.outcome(), catalog, broodWar))
                    .append(' ').append(t.cardText().replaceAll("\\s+", " ").trim()).append('\n');
        }
        out.append("\n# Combat deck composition: ").append(total).append(" cards, ").append(reinforcements)
                .append(" reinforcements; standards by icons and major attack/health:\n");
        standards.forEach((k, n) -> out.append("- ").append(n).append("x ").append(k).append('\n'));
        out.append('\n');
    }

    private static String outcome(TechnologyOutcome outcome, Catalog catalog, boolean broodWar) {
        return switch (outcome) {
            case TechnologyOutcome.JoinsCombatDeckAsStandard s -> "Combat deck standard " + icons(s.matchingUnits(), catalog, broodWar)
                    + " " + s.majorAttack() + "/" + s.majorHealth() + " (minor " + s.minorAttack() + "/" + s.minorHealth() + ").";
            case TechnologyOutcome.JoinsCombatDeckAsReinforcement r -> "Combat deck reinforcement " + icons(r.matchingUnits(), catalog, broodWar) + ".";
            case TechnologyOutcome.PermanentPlayAreaEffect p -> "Stays in the play area."
                    + (p.unlock().isEmpty() ? "" : " Unlocks a unit for Build orders.");
        };
    }

    static String icons(UnitIconSet icons, Catalog catalog, boolean broodWar) {
        return switch (icons) {
            case UnitIconSet.Specific s -> String.join("+", s.units().stream()
                    .map(u -> UnitDefQuery.of(catalog, broodWar, u).printedName()).toList());
            case UnitIconSet.Any a -> "any unit";
            case UnitIconSet.OfType t -> "any " + t.type().name().toLowerCase() + " unit";
            case UnitIconSet.Hero h -> "hero";
        };
    }

    static void eventCards(StringBuilder out, Catalog catalog) {
        out.append("# Event cards (name: stage, copies — effect)\n");
        Map<String, List<EventCardDef>> byName = new TreeMap<>();
        for (Map.Entry<EventCardId, EventCardDef> e : catalog.eventCards().entrySet()) {
            byName.computeIfAbsent(e.getValue().printedName(), k -> new ArrayList<>()).add(e.getValue());
        }
        for (var e : byName.entrySet()) {
            EventCardDef d = e.getValue().get(0);
            out.append("- ").append(e.getKey()).append(": Stage ").append(d.stage()).append(", ").append(e.getValue().size())
                    .append(d.strategy() ? ", strategy card" : "").append(d.keepInPlayArea() ? ", stays in play" : "")
                    .append(" — ").append(oneLine(d.cardText())).append('\n');
        }
        out.append('\n');
    }

    private static String oneLine(String text) {
        String t = text.replaceAll("\\s+", " ").trim();
        int stop = t.indexOf(". ");
        return stop > 40 && stop < t.length() - 1 ? t.substring(0, stop + 1) : (t.length() > 160 ? t.substring(0, 157) + "…" : t);
    }

    private static void outputRules(StringBuilder out, boolean broodWar) {
        out.append("# How to plan a round\n")
                .append("1. Look at the board first: what pays conquest points each round, what is free to take, what the enemy can reach, ")
                .append("what you would lose if you moved.\n")
                .append("2. Pick one goal that is worth the round. Found a base next door while it is free; take or hold conquest points; ")
                .append("break an attack before it lands; otherwise grow the economy.\n")
                .append("3. Write the orders in the order they execute. Check for each one: will the units, the transport, the building and ")
                .append("the workers it needs be there at that moment? An earlier Build can supply them.\n")
                .append("4. Check the board you leave behind: every base has a guard, no single unit stands where a group can reach it.\n\n")
                .append("You are asked again before every order you place and every order you execute, and in battles. Each time look at what the ")
                .append("others did since, and change whatever is not the best use of the round any more.\n\n")
                .append("# Output rules\n")
                .append("- Answer with one JSON object and nothing else: a plan matching the schema below, unless you are asked to pick from options.\n")
                .append("- orders are listed in execution order, first to execute first; the token stacks are derived from that. The enemy ")
                .append("acts between your orders.\n")
                .append("- A Mobilize is placed on the planet the units go TO. Units come from that planet or over your own transport from a ")
                .append("planet next to it. List every move; a unit you do not list stays where it is.\n")
                .append("- A Mobilize with empty moves is a reserve: what it does is decided when it executes. As the last order on a planet ")
                .append("the enemy can reach, it takes back an area you held as the round began and he took, or puts a unit on a free conquest ")
                .append(broodWar ? "or strategic area" : "area").append("; otherwise it becomes an Event card. It never empties another conquest area or a base.\n")
                .append(broodWar ? "- A Defend takes one of the four orders and happens at once, before anything executes: it brings the listed units "
                        + "into one area you hold and puts a guard token there, +2 health in every skirmish of a battle for it. All its moves have "
                        + "that area as toArea; to bring nobody, list one move with count 0, because the move names the area. Use it for a base or "
                        + "conquest area the enemy can reach.\n" : "- There is no Defend in this game.\n")
                .append("- To found a base next door: Mobilize to the planet, then Build there with a base in the area you landed in. Without a ")
                .append("transport, a Build at home that buys it goes first.\n")
                .append("- An area marked flyers-only takes flying units only, ground-only ground units only. limit is the most units an area holds; ")
                .append("an attack may bring two more.\n")
                .append("- One Mobilize may enter one enemy area.\n")
                .append("- Units move one at a time and no area may go over its limit on the way, so two full areas cannot swap units.\n")
                .append("- The enemy's token may lie on top of yours, so an order can be held up and a later one go first. Moves take units ")
                .append("from the area you name; where they are not there yet, the order waits, or does nothing if it cannot.\n")
                .append("- A Build that builds nothing and a Mobilize that moves no unit draw an Event card when they end.\n")
                .append("- buys are bought in the listed order while the workers last. Leave buys empty to let them be chosen for you.\n")
                .append("- An attack that failed last round fails again unless you bring more, better cards or other units, or he is weaker now.\n")
                .append("- Event cards in play in front of you are not part of the plan: you are asked about each when it can be used, such as an extra ")
                .append("order as the Planning Phase begins or ends, or your workers back before you execute a Build.\n")
                .append("- The plans written by rule all work. Use one, change one, or write a better one.\n\n")
                .append("## Plan schema\n").append(PlanSchema.text()).append('\n');
    }

    private static boolean available(engine.catalog.ComponentAvailability availability, boolean broodWar) {
        return switch (availability) {
            case BOTH -> true;
            case BASE_ONLY -> !broodWar;
            case BROOD_WAR_ONLY -> broodWar;
        };
    }
}
