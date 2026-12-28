package ai.strategist.context;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Plan;
import ai.api.Priority;
import ai.api.RoundPlan;
import ai.api.SituationReport;
import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.board.BoardText;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.UnitIconSet;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.EventCardDef;
import engine.catalog.EventCardKind;
import engine.catalog.LeadershipCardDef;
import engine.catalog.Stage;
import engine.command.Command;
import engine.query.ConstructionQuery;
import engine.query.ComponentLimitQuery;
import engine.query.LeadershipChoiceQuery;
import engine.query.RegroupingQuery;
import engine.query.ResourcePaymentQuery;
import engine.query.UnitQuery;
import engine.query.VariantQuery;
import engine.query.WinQuery;
import engine.state.Base;
import engine.state.CardId;
import engine.state.EventCard;
import engine.state.EventCardLocation;
import engine.state.Frame;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.Player;
import engine.state.PlayerId;
import engine.state.ResourceCardId;
import engine.state.Unit;
import engine.state.UnitLocation;
import engine.view.RedactedOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.pcollections.PVector;

/**
 * The brain-side half of context assembly (docs/architecture.md §5.6.2, §7.5): renders a seat's
 * view, memory and profile into a {@link SituationReport} — board text, player panels, our hand
 * with card texts, readable Event cards, the belief digest (threat map, End-Draws-Near count,
 * Event-deck stage, conquest pace), the universe of ids a plan may name, and the assumptions a plan
 * computed from it will carry. Pure in its inputs; no engine type leaves through the report.
 */
public final class ReportBuilder {

    /** The parts of a report the caller supplies beyond the view. */
    public record Extras(
            String gameId,
            CallKind callKind,
            Priority priority,
            long deadlineMs,
            Optional<Plan> lastPlan,
            SituationReport.Budget budget,
            String delta,
            List<SituationReport.Candidate> candidates,
            SituationReport.Question question) {

        public static Extras background(String gameId, CallKind kind) {
            return new Extras(gameId, kind, Priority.BACKGROUND, 45_000, Optional.empty(),
                    new SituationReport.Budget(0, 0), "", List.of(), SituationReport.Question.NONE);
        }
    }

    private final Catalog catalog;

    public ReportBuilder(Catalog catalog) {
        this.catalog = catalog;
    }

    public SituationReport build(SeatInput input, SeatMemory memory, PolicyProfile profile, Extras extras) {
        Board b = new Board(input.view(), catalog);
        PlayerId me = b.me();
        Player mine = b.mine();
        int cycle = memory.ownOrders().size() + 1;
        List<SituationReport.PlanetInfo> planets = new ArrayList<>();
        for (PlanetId p : b.placedPlanets()) {
            planets.add(new SituationReport.PlanetInfo(p.name(), b.planetDef(p).printedName(), b.areaCount(p),
                    b.mayPlaceOrder(me, p)));
        }
        List<String> players = b.state().players().values().stream().map(p -> p.id().leader()).sorted().toList();
        SituationReport.Universe universe = new SituationReport.Universe(planets, players, opponents(b), memory.round(), cycle);
        Assumptions assumptions = new Assumptions(input.seq(), memory.round(), profile.doctrine().name(),
                planetsHash(b), ownFaceDown(memory));
        return new SituationReport(
                extras.gameId(), me.leader(), input.seq(), extras.callKind(), extras.priority(), extras.deadlineMs(),
                mine.faction().name(), b.broodWar(), phase(b, memory, input), BoardText.render(b), GameOptions.describe(b) + panels(b) + means(b),
                hand(mine), eventCardsHeld(b), beliefs(b, memory), extras.candidates(),
                new SituationReport.ProfileSummary(profile.doctrine().name(), profile.temperament().name(),
                        KnowledgeBase.persona(mine.faction())),
                extras.lastPlan(), extras.budget(), extras.delta(), extras.question(), universe, assumptions);
    }

    /** The factions we play against, each once. */
    public static List<String> opponents(Board b) {
        return b.state().players().values().stream()
                .filter(p -> !p.id().equals(b.me()) && !b.teammate(b.me()).equals(Optional.of(p.id())))
                .map(p -> p.faction().name()).distinct().sorted().toList();
    }

    /** Our own face-down orders as the plan's assumptions list them. */
    public static List<Assumptions.Placement> ownFaceDown(SeatMemory memory) {
        List<Assumptions.Placement> out = new ArrayList<>();
        for (PlacedOrder o : memory.ownOrders()) {
            kind(o.type()).ifPresent(k -> out.add(new Assumptions.Placement(k, o.planet().name())));
        }
        return out;
    }

    public static Optional<RoundPlan.OrderKind> kind(OrderType type) {
        return switch (type) {
            case BUILD -> Optional.of(RoundPlan.OrderKind.BUILD);
            case MOBILIZE -> Optional.of(RoundPlan.OrderKind.MOBILIZE);
            case RESEARCH -> Optional.of(RoundPlan.OrderKind.RESEARCH);
            case STAR -> Optional.empty();
        };
    }

    /**
     * A digest of what a plan reasons about (docs/architecture.md §5.10 "a hash of the planets"):
     * per placed planet its areas' unit counts by controller and bases. Changes when units move or
     * a base falls; not when a token lands (the surprise detectors of §5.11 watch the stacks) and
     * not when a hand changes.
     */
    public static String planetsHash(Board b) {
        StringBuilder s = new StringBuilder();
        for (PlanetId p : b.placedPlanets()) {
            s.append(p.name()).append(':');
            for (int a = 0; a < b.areaCount(p); a++) {
                Map<String, Integer> byOwner = new TreeMap<>();
                for (Unit u : b.unitsIn(p, a)) {
                    byOwner.merge(UnitQuery.controllerOf(u).leader(), 1, Integer::sum);
                }
                s.append(a).append(byOwner);
                b.baseIn(p, a).ifPresent(base -> s.append("B").append(base.id().owner().leader()));
            }
            s.append(';');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String phase(Board b, SeatMemory memory, SeatInput input) {
        Optional<Frame> top = b.top();
        if (top.isEmpty()) {
            return "unknown";
        }
        int cycle = memory.ownOrders().size() + 1;
        return switch (top.get()) {
            case Frame.PlanningFrame f -> "Planning, round " + memory.round() + ", cycle " + Math.min(cycle, GameOptions.ordersPerRound(b)) + " of " + GameOptions.ordersPerRound(b)
                    + (input.legal().stream().anyMatch(c -> c instanceof Command.PlaceOrder) ? ", you place next" : ", waiting for others")
                    + memory.ownOrders().stream().map(o -> "; our " + o.type().name().toLowerCase() + " on " + o.planet().name())
                            .reduce("", String::concat);
            case Frame.ExecutionFrame f -> "Execution, round " + memory.round() + ", " + f.current().leader() + " to act"
                    + memory.ownOrders().stream().map(o -> "; our " + o.type().name().toLowerCase() + " on " + o.planet().name()
                            + " face-down").reduce("", String::concat);
            case Frame.RegroupingFrame f -> "Regrouping, round " + memory.round() + ", step " + f.step();
            case Frame.BattleFrame f -> "Battle on " + f.planet().name() + " area " + f.areaIndex() + ", " + f.attacker().leader()
                    + " attacks " + f.defender().leader() + ", step " + f.step();
            default -> top.get().getClass().getSimpleName().replace("Frame", "") + ", round " + memory.round();
        };
    }

    static String panels(Board b) {
        StringBuilder out = new StringBuilder();
        for (PlayerId p : b.state().players().keySet().stream().sorted(Comparator.comparing(PlayerId::leader)).toList()) {
            Player pl = b.player(p);
            out.append(p.leader()).append(p.equals(b.me()) ? " (you) " : " ").append(pl.faction())
                    .append(WinQuery.isOut(b.state(), p) ? " ELIMINATED" : "")
                    .append(b.teammate(p).map(t -> ", teammate " + t.leader()).orElse(""))
                    .append(": cp ").append(pl.conquestPoints())
                    .append(", workers ").append(pl.workerPool().available()).append(" free of ")
                    .append(pl.workerPool().available() + pl.workerPool().unavailable()
                            + pl.workerPool().working().values().stream().mapToInt(Integer::intValue).sum())
                    .append(", buildings ").append(new TreeMap<>(pl.buildingLevels()))
                    .append(", modules ").append(new TreeMap<>(pl.moduleCounts()))
                    .append(", play-area tech ").append(pl.playAreaTechnologies().size())
                    .append(", hand ").append(p.equals(b.me()) ? pl.hand().size() : b.view().handSizes().getOrDefault(p, 0))
                    .append(", drawn Event cards ").append(b.view().drawnEventCardCounts().getOrDefault(p, 0))
                    .append(", discard ").append(pl.discardPile().size())
                    .append(", tech deck ").append(b.view().technologyDeckSizes().getOrDefault(p, 0))
                    .append(", bases ");
            for (Base base : b.basesOf(p)) {
                out.append(base.planet().name()).append('/').append(base.areaIndex()).append(' ');
            }
            out.append('\n');
            pl.chosenLeadershipCards().stream().map(id -> b.catalog().leadershipCards().get(id)).filter(java.util.Objects::nonNull)
                    .sorted(Comparator.comparing(LeadershipCardDef::stage)).forEach(c -> out.append("  Leadership card ")
                            .append(c.printedName()).append(" (Stage ").append(c.stage()).append("): ")
                            .append(c.cardText().replaceAll("\\s+", " ").trim()).append('\n'));
        }
        return out.toString();
    }

    /** The conquest points the next Regrouping pays if nothing changes: the areas held ({@code REGR-BG-110}) and the Overmind's card. */
    static int income(Board b, PlayerId p) {
        return RegroupingQuery.conquestPointsControlled(b.state(), b.catalog(), p)
                + (LeadershipChoiceQuery.overmindConquestPointGrantHolder(b.state(), b.catalog()).filter(p::equals).isPresent() ? 1 : 0);
    }

    /** What we can pay for and build this round, and where our transports are missing. */
    static String means(Board b) {
        Player mine = b.mine();
        StringBuilder out = new StringBuilder("You can build now: ");
        out.append(String.join(", ", b.catalog().units().keySet().stream().filter(u -> b.canBuildUnitType(b.me(), u))
                .map(u -> u.key() + " " + b.def(u).cost().mineral() + "/" + b.def(u).cost().gas() + " (" + Math.max(0,
                        ComponentLimitQuery.unitComponentLimit(b.state(), b.catalog(), b.me(), u) - ComponentLimitQuery.unitsInPlay(b.state(), b.me(), u)) + " pieces left)").sorted().toList()));
        out.append(". Units per Build order: at most ")
                .append(ConstructionQuery.unitBuildLimit(b.state(), b.catalog(), mine, false)).append(".\nYour resource cards: ");
        Map<String, Integer> byType = new TreeMap<>();
        for (ResourceCardId card : ResourcePaymentQuery.availableResourceCards(b.state(), b.catalog(), b.me())) {
            ResourcePaymentQuery.typeOf(b.state(), b.catalog(), card).ifPresent(t -> byType.merge(t.name().toLowerCase(),
                    ResourcePaymentQuery.capacityOf(b.state(), b.catalog(), card).orElse(0), Integer::sum));
        }
        out.append(byType).append(" workers' worth. Each free worker pays one mineral or gas a round.\nYour resource tokens: ")
                .append(new TreeMap<>(mine.resourceTokens())).append(". Routes from your planets without a transport of yours: ");
        List<String> missing = new ArrayList<>();
        for (PlanetId p : b.placedPlanets()) {
            if (b.baseOf(b.me(), p).isEmpty()) {
                continue;
            }
            for (PlanetId next : b.adjacent(p)) {
                if (b.transportRoutesOf(b.me(), p).stream().noneMatch(r -> b.routePlanets(r).contains(next))) {
                    missing.add(p.name() + "-" + next.name());
                }
            }
        }
        return out.append(missing.isEmpty() ? "none" : String.join(", ", missing)).append(".\n").toString();
    }

    List<SituationReport.CardText> hand(Player mine) {
        List<SituationReport.CardText> out = new ArrayList<>();
        for (CardId id : mine.hand().stream().sorted(Comparator.comparingInt(CardId::index)).toList()) {
            CardDef def = catalog.cards().get(id);
            String text = switch (def) {
                case CardDef.CombatCard.Standard s -> s.majorAttack() + "/" + s.majorHealth() + " with " + icons(s.matchingUnits())
                        + ", else " + s.minorAttack() + "/" + s.minorHealth() + ". " + s.cardText();
                case CardDef.CombatCard.Reinforcement r -> "reinforcement for " + icons(r.matchingUnits()) + ". " + r.cardText();
                case CardDef.TechnologyCard t -> "technology " + t.cardText();
            };
            out.add(new SituationReport.CardText("c" + id.index(), def.printedName(), text.replaceAll("\\s+", " ").trim()));
        }
        return out;
    }

    private static String icons(UnitIconSet icons) {
        return switch (icons) {
            case UnitIconSet.Specific s -> String.join(", ", s.units().stream().map(u -> u.key()).sorted().toList());
            case UnitIconSet.Any a -> "any unit";
            case UnitIconSet.OfType t -> "any " + t.type().name().toLowerCase(java.util.Locale.ROOT) + " unit";
            case UnitIconSet.Hero h -> "the hero " + h.card();
        };
    }

    List<String> eventCardsHeld(Board b) {
        List<String> out = new ArrayList<>();
        for (EventCard c : b.state().eventCards().values()) {
            if (c.location() instanceof EventCardLocation.Revealed r && r.player().equals(b.me())) {
                EventCardDef def = catalog.eventCards().get(c.id());
                out.add(def.printedName() + " (Stage " + def.stage() + "): " + def.cardText().replaceAll("\\s+", " ").trim());
            }
        }
        return out;
    }

    String beliefs(Board b, SeatMemory memory) {
        StringBuilder out = new StringBuilder();
        ThreatMap threats = ThreatMap.forPlayer(b, b.me());
        out.append("Enemy force able to reach each of our planets this round (strength/units): ");
        boolean any = false;
        for (PlanetId p : b.placedPlanets()) {
            if (b.unitsOf(b.me(), p).isEmpty() && b.baseOf(b.me(), p).isEmpty()) {
                continue;
            }
            ThreatMap.Threat t = threats.at(p);
            out.append(p.name()).append(' ').append(String.format(java.util.Locale.ROOT, "%.0f", t.strength())).append('/')
                    .append(t.units()).append("; ");
            any = true;
        }
        if (!any) {
            out.append("none; ");
        }
        out.append('\n');
        int endDrawsNear = 0;
        Stage stage = Stage.I;
        for (EventCard c : b.state().eventCards().values()) {
            EventCardDef def = catalog.eventCards().get(c.id());
            boolean seen = !(c.location() instanceof EventCardLocation.DrawnUnread);
            if (seen && def.stage().compareTo(stage) > 0) {
                stage = def.stage();
            }
            if (c.location() instanceof EventCardLocation.InCommonPlayArea && def.kind() == EventCardKind.END_DRAWS_NEAR) {
                endDrawsNear++;
            }
        }
        out.append("Event deck: ").append(b.view().eventDeckSize()).append(" cards left, stage reached ").append(stage)
                .append(!b.wonByPoints() ? ".\n" : ", \"The End Draws Near\" resolved " + endDrawsNear
                        + " (two end the game, WIN-BG-070).\n");
        if (b.wonByPoints()) {
            conquestPace(out, b);
        }
        List<SeatMemory.RevealedOrder> reveals = memory.revealedThisRound();
        if (!reveals.isEmpty()) {
            out.append("Orders revealed this round: ");
            for (SeatMemory.RevealedOrder r : reveals) {
                out.append(r.owner().leader()).append(' ').append(r.type().name().toLowerCase()).append(" on ").append(r.planet().name()).append("; ");
            }
            out.append('\n');
        }
        for (PlayerId opp : b.opponents()) {
            int tokens = 0;
            for (PVector<RedactedOrder> stack : b.view().orderStacks().values()) {
                for (RedactedOrder o : stack) {
                    if (o.owner().equals(opp)) {
                        tokens++;
                    }
                }
            }
            long units = b.state().units().values().stream()
                    .filter(u -> UnitQuery.controllerOf(u).equals(opp) && u.location() instanceof UnitLocation.InArea).count();
            out.append(opp.leader()).append(": ").append(tokens).append(" face-down tokens, ").append(units).append(" units on the board, ")
                    .append(b.transportsOf(opp).size()).append(" transports.\n");
        }
        return out.toString();
    }

    /** Who is how close to the Normal Victory; under Team Play each player's numbers are his team's together. */
    private void conquestPace(StringBuilder out, Board b) {
        List<PlayerId> players = b.state().players().keySet().stream().filter(p -> !WinQuery.isOut(b.state(), p))
                .sorted(Comparator.comparing(PlayerId::leader)).toList();
        out.append("Conquest pace (cp now + income per round, of the cp needed to win): ");
        StringBuilder close = new StringBuilder();
        for (PlayerId p : players) {
            int points = b.conquestPoints(p);
            int income = VariantQuery.teamOf(b.state(), p).stream().mapToInt(member -> income(b, member)).sum();
            int threshold = WinQuery.normalVictoryThreshold(b.state(), catalog, p);
            out.append(p.leader()).append(' ').append(points).append('+').append(income).append(" of ").append(threshold).append("; ");
            if (points + income >= threshold) {
                close.append(p.equals(b.me()) ? "You reach the victory threshold at the end of this round if you keep your conquest income.\n"
                        : b.friendly(p) ? "" : p.leader()
                        + " reaches the victory threshold at the end of this round unless you take conquest income from him.\n");
            }
        }
        out.append('\n').append(close);
    }
}
