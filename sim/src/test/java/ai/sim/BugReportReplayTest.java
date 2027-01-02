package ai.sim;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.eval.TechnologyFit;
import ai.brain.plan.RankedPlacement;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.reflex.Situation;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Bot;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.brain.wire.WireCodec;
import ai.playbook.PlaybookOrderPlanner;
import ai.sim.postmortem.JournalReplay;
import ai.strategist.client.StrategistClient;
import ai.strategist.seat.PlanSeat;
import ai.tactician.TacticalBot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import engine.ReduceResult;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.CatalogFixtures;
import engine.catalog.ComponentAvailability;
import engine.catalog.EventCardDef;
import engine.command.Command;
import engine.event.Event;
import engine.state.Base;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.view.EventRedactor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Games players reported, replayed exactly from the bug-report issue's command journal
 * (docs/fixing-bot-behaviour.md §5.3) up to the decision the report was about, and decided again by
 * the bot the container would have built for that seat. The journals under {@code journals/} are
 * the issues' "server event log" commands in the server's own JSONL journal form.
 */
class BugReportReplayTest {

    private static final PlayerId P1 = new PlayerId("player1");
    private static final PlayerId P2 = new PlayerId("player2");

    /**
     * ui-browser#71 (Brood War, Medium): player2 opened a Mobilize on Pridewater — an empty planet
     * next to its base, with its transport on the connecting route and a Build waiting below to
     * found a base there ({@code BLD-BG-120}) — and passed it without moving a unit, in round 1 and
     * again in round 2. The stance search had scored staying home above landing: nothing in the
     * evaluator valued units on an expansion's resource areas until the base and the cards existed,
     * and round 2 never searched at all, reusing round 1's stance for the recurring order id.
     */
    @Test
    void uiBrowser71TheMediumBotLandsOnPridewater() {
        JournalReplay.Game recorded = JournalReplay.loadServerJournal(journal("ui-browser-71.jsonl"));
        // Since rulesEngine 25 the first pass draws an Event card, so player1 no longer gets the one played here.
        List<Command> commands = new ArrayList<>(recorded.commands());
        commands.replaceAll(c -> c instanceof Command.PlayEventCard e && e.player().equals(P1) ? new Command.DeclineEventCards(P1) : c);
        JournalReplay.Game game = new JournalReplay.Game(recorded.players(), recorded.ruleset(), recorded.seed(), commands);
        Arena arena = new Arena(asRecorded(CatalogFixtures.m1Stub()));
        // The seat's profile in the container: SC_PROFILE=random, SC_SEED = the game's seed.
        PolicyProfile profile = PolicyProfile.random(DecisionRng.of(game.seed(), P2, -1));
        List<Integer> passes = new ArrayList<>();
        for (int i = 0; i < game.commands().size(); i++) {
            if (game.commands().get(i) instanceof Command.PassMobilizeStep pass && pass.player().equals(P2)) {
                passes.add(i);
            }
        }
        assertTrue(passes.size() == 2, "the report's journal has two passed Mobilizes, found " + passes);
        for (int index : passes) {
            JournalReplay.Position pos = JournalReplay.positionBefore(game, index, arena.engine());
            SeatInput input = pos.inputFor(P2, arena.engine());
            assertTrue(input.legal().stream().anyMatch(c -> c instanceof Command.TransportUnit),
                    "the engine offers a transport onto Pridewater at command " + index);
            TacticalBot bot = new TacticalBot(P2, arena.catalog(), profile, game.seed(), TacticalBot.Budget.MEDIUM);
            Decision d = bot.decide(input, pos.memories().get(P2));
            assertInstanceOf(Command.TransportUnit.class, d.command(),
                    () -> "at command " + index + " (seq " + pos.seq() + ") the bot answered " + d.command()
                            + " via " + d.provider() + "; candidates " + d.candidates());
            assertFalse(d.provider().contains("[STAY]"), d.provider());
        }
    }

    /**
     * ui-browser#71, second report: the same seat — Zealots, Dragoons, a level-2 Gateway — bought
     * Cloaking Field, a play-area technology that does nothing without an Arbiter supporting in a
     * battle, a Stargate and a unit away. The Research scorer read nothing about which units a
     * technology is for; Feedback (Dark Archon) and Cloaking Field topped its list.
     */
    @Test
    void uiBrowser71TheMediumBotBuysATechnologyItsUnitsCanUse() {
        JournalReplay.Game game = JournalReplay.loadServerJournal(journal("ui-browser-71.jsonl"));
        Arena arena = new Arena(asRecorded(CatalogFixtures.m1Stub()));
        PolicyProfile profile = PolicyProfile.random(DecisionRng.of(game.seed(), P2, -1));
        int index = -1;
        for (int i = 0; i < game.commands().size(); i++) {
            if (game.commands().get(i) instanceof Command.PurchaseTechnology p && p.player().equals(P2)) {
                index = i;
                break;
            }
        }
        assertTrue(index > 0, "the report's journal has player2's technology purchase");
        JournalReplay.Position pos = JournalReplay.positionBefore(game, index, arena.engine());
        SeatInput input = pos.inputFor(P2, arena.engine());
        Board b = new Board(input.view(), arena.catalog());
        TacticalBot bot = new TacticalBot(P2, arena.catalog(), profile, game.seed(), TacticalBot.Budget.MEDIUM);
        Decision d = bot.decide(input, pos.memories().get(P2));
        assertInstanceOf(Command.PurchaseTechnology.class, d.command(), () -> d.command() + " via " + d.provider());
        String bought = ((Command.PurchaseTechnology) d.command()).techName();
        TechnologyFit fit = null;
        for (CardId id : b.mine().technologyDeck()) {
            if (b.catalog().cards().get(id) instanceof CardDef.TechnologyCard t && t.techName().equals(bought)) {
                fit = TechnologyFit.of(b, t);
                break;
            }
        }
        assertNotEquals(TechnologyFit.UNREACHABLE, fit, () -> "bought " + bought + " via " + d.provider() + "; " + d.candidates());
        assertNotEquals("Cloaking Field", bought);
    }

    /**
     * ui-browser#88 (Brood War): player2 placed a Mobilize on Abaddon, an empty planet next to its
     * transport, and later in the same round a Build on top of it. The last token placed executes
     * first ({@code PLAN-BG-080}), so the Build ran before any unit landed, had no base to found
     * ({@code BLD-BG-120}) and was traded for an Event card. The playbook planner still offered the
     * Build as the first step of "Build below, Mobilize on top" although our Mobilize was already
     * underneath, and the planning search took it. Now that step is not offered once the token it
     * must stay below is on the planet, and the bot places something else.
     */
    @Test
    void uiBrowser88TheBotDoesNotCoverItsOwnExpansionMobilizeWithTheBuild() {
        JournalReplay.Game game = JournalReplay.loadServerJournal(journal("ui-browser-88-89.jsonl"));
        Arena arena = new Arena(CatalogFixtures.m1Stub());
        PolicyProfile profile = PolicyProfile.random(DecisionRng.of(game.seed(), P2, -1));
        PlanetId abaddon = new PlanetId("abaddon");
        int index = -1;
        for (int i = 0; i < game.commands().size(); i++) {
            if (game.commands().get(i) instanceof Command.PlaceOrder p && p.player().equals(P2)
                    && p.type() == OrderType.BUILD && p.planet().equals(abaddon)) {
                index = i;
                break;
            }
        }
        assertTrue(index > 0, "the report's journal has player2's Build on Abaddon");
        JournalReplay.Position pos = JournalReplay.positionBefore(game, index, arena.engine());
        SeatInput input = pos.inputFor(P2, arena.engine());
        SeatMemory memory = pos.memories().get(P2);
        assertTrue(memory.hasOwnOrder(abaddon, OrderType.MOBILIZE), "player2's Mobilize already sits on Abaddon");

        Situation s = new Situation(DecisionRouter.classify(input.view(), input.legal()), input, memory,
                new Board(input.view(), arena.catalog()), profile, DecisionRng.of(game.seed(), P2, input.seq()));
        List<RankedPlacement> ranked = new PlaybookOrderPlanner().rank(s, s.offered(Command.PlaceOrder.class));
        for (RankedPlacement r : ranked) {
            if (r.command().type() == OrderType.BUILD && r.command().planet().equals(abaddon)) {
                assertTrue(r.playInstance().isEmpty(), () -> "the Build on Abaddon still serves " + r.playInstance());
            }
        }
        TacticalBot bot = new TacticalBot(P2, arena.catalog(), profile, game.seed(), TacticalBot.Budget.MEDIUM);
        Decision d = bot.decide(input, memory);
        Command.PlaceOrder placed = assertInstanceOf(Command.PlaceOrder.class, d.command());
        assertFalse(placed.type() == OrderType.BUILD && placed.planet().equals(abaddon),
                () -> "the bot covered its own Mobilize on Abaddon again via " + d.provider() + "; " + d.candidates());
    }

    /**
     * ui-browser#89 (Brood War), same game, round 2: player2's revealable tokens were a Mobilize on
     * Hydrax (an attack on player1's home: two units in reach from Abaddon) and a Mobilize on Helios
     * with its own Build below. It revealed the attack first, and passed it. Revealing Helios first
     * lets that Build put units and a transport on the Helios–Hydrax route ({@code BLD-BG-020},
     * {@code MOB-BG-040}/{@code 070}) before the attack goes in. Played on from the reported
     * position (player1 by reflex), the bot now reveals Helios, builds, and attacks Hydrax with the
     * units it built.
     */
    @Test
    void uiBrowser89TheBotBuildsBeforeTheAttackItFeeds() {
        JournalReplay.Game game = JournalReplay.loadServerJournal(journal("ui-browser-88-89.jsonl"));
        Arena arena = new Arena(CatalogFixtures.m1Stub());
        PolicyProfile profile = PolicyProfile.random(DecisionRng.of(game.seed(), P2, -1));
        PlanetId hydrax = new PlanetId("hydrax");
        PlanetId helios = new PlanetId("helios");
        int index = -1;
        for (int i = 0; i < game.commands().size(); i++) {
            if (game.commands().get(i) instanceof Command.RevealOrder r && r.player().equals(P2) && r.planet().equals(hydrax)) {
                index = i;
            }
        }
        assertTrue(index > 0, "the report's journal has player2 revealing its Mobilize on Hydrax");
        JournalReplay.Position pos = JournalReplay.positionBefore(game, index, arena.engine());
        GameState state = pos.state();
        Map<PlayerId, SeatMemory> memories = new HashMap<>(pos.memories());
        Map<PlayerId, Bot> bots = Map.of(
                P2, new TacticalBot(P2, arena.catalog(), profile, game.seed(), TacticalBot.Budget.MEDIUM),
                P1, new ReflexBot(P1, arena.catalog(), PolicyProfile.DEFAULT, game.seed(), new PlaybookOrderPlanner()));
        List<Command> p2Commands = new ArrayList<>();
        long seq = pos.seq();
        while (!(state.flow().stack().get(0) instanceof Frame.RegroupingFrame) && seq < pos.seq() + 300) {
            PlayerId seat = arena.engine().legalCommands(state, P2).isEmpty() ? P1 : P2;
            List<Command> legal = arena.engine().legalCommands(state, seat);
            assertFalse(legal.isEmpty(), "nobody may act at " + state.flow().stack());
            Decision d = bots.get(seat).decide(new SeatInput(arena.engine().viewFor(state, seat), legal, seq++), memories.get(seat));
            ReduceResult.Reduced r = assertInstanceOf(ReduceResult.Reduced.class, arena.engine().reduce(state, d.command()));
            memories.put(seat, memories.get(seat).afterDecision(d));
            for (Event e : r.events()) {
                memories.replaceAll((p, m) -> m.afterEvent(EventRedactor.redact(e, p)));
            }
            if (seat.equals(P2)) {
                p2Commands.add(d.command());
            }
            state = r.state();
        }
        assertInstanceOf(Command.RevealOrder.class, p2Commands.get(0));
        assertTrue(((Command.RevealOrder) p2Commands.get(0)).planet().equals(helios),
                () -> "player2 revealed " + p2Commands.get(0) + " first");
        int build = indexOf(p2Commands, c -> c instanceof Command.BuildTransport || c instanceof Command.BuildUnit);
        int attack = indexOf(p2Commands, c -> c instanceof Command.TransportUnit t && t.route().index() == 0);
        assertTrue(build >= 0, () -> "the Helios Build bought nothing: " + p2Commands);
        assertTrue(attack > build, () -> "no unit went in over the Helios–Hydrax route after the Build: " + p2Commands);
    }

    /**
     * ui-browser#102 (Brood War): player2's three Wraiths won the battle for Avernus Station's
     * flying-only area 1 (unit limit 2), so one had to retreat ({@code BTL-BG-260}). Over its
     * transport to Hydrax it could reach area 1 — empty, flying-only, a conquest point — or area 2,
     * its base, already full but for the Assist module's slot. The bot took the base: the retreat
     * scorer gave a base area +6 and own units +3, and a conquest point nothing, so the free point
     * never had a chance. The reported state is the one after the retreat; the position before it
     * is that state with the Wraith back in the contested area and the battle's Step 9 reopened.
     */
    @Test
    void uiBrowser102TheRetreatingWraithTakesTheFreeConquestPoint() {
        Arena arena = new Arena(CatalogFixtures.m1Stub());
        GameState state = beforeTheRetreat();
        long seed = state.rng().seed();
        List<Command> legal = arena.engine().legalCommands(state, P2);
        assertTrue(legal.stream().anyMatch(c -> c instanceof Command.Retreat r && r.destAreaIndex() == 1),
                () -> "the engine offers the retreat onto Hydrax area 1: " + legal);
        SeatInput input = new SeatInput(arena.engine().viewFor(state, P2), legal, 686);
        List<Bot> bots = List.of(
                new ReflexBot(P2, arena.catalog(), PolicyProfile.DEFAULT, seed, new PlaybookOrderPlanner()),
                new TacticalBot(P2, arena.catalog(), PolicyProfile.random(DecisionRng.of(seed, P2, -1)), seed,
                        TacticalBot.Budget.MEDIUM),
                planSeat(arena, seed));
        for (Bot bot : bots) {
            Decision d = bot.decide(input, SeatMemory.fresh(P2));
            Command.Retreat retreat = assertInstanceOf(Command.Retreat.class, d.command());
            assertTrue(retreat.destAreaIndex() == 1 && retreat.route().isPresent(),
                    () -> bot.getClass().getSimpleName() + " retreated to " + retreat + " via " + d.provider()
                            + "; candidates " + d.candidates());
        }
    }

    /**
     * ui-browser#71 and #88 again, for the AI as it is now: from the reported games' first placement
     * it plans the round itself, lands and founds a second base in that same round. It neither passes
     * a Mobilize without a move nor trades an order away.
     */
    @Test
    void uiBrowser71And88TheAiFoundsItsSecondBaseInTheFirstRound() {
        for (String name : List.of("ui-browser-71.jsonl", "ui-browser-88-89.jsonl")) {
            Arena arena = new Arena(name.contains("71") ? asRecorded(CatalogFixtures.m1Stub()) : CatalogFixtures.m1Stub());
            Played round = playRound(arena, JournalReplay.loadServerJournal(journal(name)), 1);
            assertTrue(basesOf(round.end(), P2) >= 2, () -> name + ": no second base; " + round.commands());
            assertEveryOrderWasUsed(name, round);
        }
    }

    /** ui-browser#89's second round, planned by the AI as it is now: no attack is opened and then passed. */
    @Test
    void uiBrowser89TheAiUsesEveryOrderOfTheSecondRound() {
        Arena arena = new Arena(CatalogFixtures.m1Stub());
        assertEveryOrderWasUsed("ui-browser-88-89.jsonl round 2",
                playRound(arena, JournalReplay.loadServerJournal(journal("ui-browser-88-89.jsonl")), 2));
    }

    private record Played(GameState end, List<Command> commands) {
    }

    private static void assertEveryOrderWasUsed(String name, Played round) {
        assertTrue(round.commands().stream().noneMatch(c -> c instanceof Command.TakeEventCardOption),
                () -> name + ": an order was traded for an Event card; " + round.commands());
        int moves = -1;
        for (Command c : round.commands()) {
            if (c instanceof Command.RevealOrder) {
                moves = 0;
            } else if (c instanceof Command.MoveUnit || c instanceof Command.TransportUnit || c instanceof Command.MoveUnitsFromLeadershipCard) {
                moves++;
            } else if (c instanceof Command.PassMobilizeStep) {
                assertTrue(moves > 0, () -> name + ": a Mobilize was passed without a move; " + round.commands());
            }
        }
    }

    /** The round from player2's first placement in it to its end: player2 is the AI, player1 the reflex bot. */
    private static Played playRound(Arena arena, JournalReplay.Game game, int round) {
        int index = -1;
        for (int i = 0; i < game.commands().size() && index < 0; i++) {
            if (game.commands().get(i) instanceof Command.PlaceOrder p && p.player().equals(P2)
                    && JournalReplay.positionBefore(game, i, arena.engine()).memories().get(P2).round() == round) {
                index = i;
            }
        }
        JournalReplay.Position pos = JournalReplay.positionBefore(game, index, arena.engine());
        GameState state = pos.state();
        Map<PlayerId, SeatMemory> memories = new HashMap<>(pos.memories());
        Map<PlayerId, Bot> bots = Map.of(P2, planSeat(arena, game.seed()),
                P1, new ReflexBot(P1, arena.catalog(), PolicyProfile.DEFAULT, game.seed(), new PlaybookOrderPlanner()));
        List<Command> commands = new ArrayList<>();
        long seq = pos.seq();
        while (!(state.flow().stack().get(0) instanceof Frame.RegroupingFrame) && seq < pos.seq() + 400) {
            PlayerId seat = arena.engine().legalCommands(state, P2).isEmpty() ? P1 : P2;
            SeatInput input = new SeatInput(arena.engine().viewFor(state, seat), arena.engine().legalCommands(state, seat), seq++);
            Decision d = bots.get(seat).decide(input, memories.get(seat));
            ReduceResult.Reduced r = assertInstanceOf(ReduceResult.Reduced.class, arena.engine().reduce(state, d.command()));
            memories.put(seat, memories.get(seat).afterDecision(d));
            for (Event e : r.events()) {
                memories.replaceAll((p, m) -> m.afterEvent(EventRedactor.redact(e, p)));
            }
            if (seat.equals(P2)) {
                commands.add(d.command());
            }
            state = r.state();
        }
        return new Played(state, commands);
    }

    private static PlanSeat planSeat(Arena arena, long seed) {
        return new PlanSeat(P2, arena.catalog(), seed, StrategistClient.NONE, "replay", Duration.ZERO);
    }

    private static long basesOf(GameState state, PlayerId player) {
        return state.bases().values().stream().map(Base::id).filter(id -> id.owner().equals(player)).count();
    }

    /**
     * The issue's state with Wraith #0 back in Avernus Station's area 1, player2's special Mobilize
     * back on the planet's stack (out of the Special Order Pool it returned to), and a Step 9
     * {@code BattleFrame} owing player2 a one-unit retreat ({@code BTL-BG-260}) on top.
     */
    private static GameState beforeTheRetreat() {
        try {
            ObjectMapper mapper = new ObjectMapper();
            ObjectNode root = (ObjectNode) mapper.readTree(BugReportReplayTest.class.getResourceAsStream("/states/ui-browser-102.json"));
            String order = "{\"owner\":\"player2\",\"type\":\"MOBILIZE\",\"special\":true,\"index\":0}";
            for (JsonNode u : root.get("units")) {
                if (u.get("key").get("type").asText().equals("terran_wraith") && u.get("key").get("index").asInt() == 0) {
                    ((ObjectNode) u.get("value")).set("location",
                            mapper.readTree("{\"@kind\":\"InArea\",\"planet\":\"avernus_station\",\"areaIndex\":1}"));
                }
            }
            ((ArrayNode) root.get("orders")).add(mapper.readTree(
                    "{\"key\":" + order + ",\"value\":{\"id\":" + order + ",\"planet\":\"avernus_station\"}}"));
            for (JsonNode s : root.get("orderStacks")) {
                if (s.get("key").asText().equals("avernus_station")) {
                    ((ArrayNode) s.get("value")).add(mapper.readTree(order));
                }
            }
            for (JsonNode p : root.get("players")) {
                if (p.get("key").asText().equals("player2")) {
                    ((ObjectNode) p.get("value")).set("specialOrderPool", mapper.createArrayNode());
                }
                ((ObjectNode) p.get("value")).set("lostComponents", // newer than the report
                        mapper.readTree("{\"specialOrders\":[],\"bases\":0}"));
            }
            root.set("scenarioItems", mapper.createArrayNode());
            ArrayNode stack = (ArrayNode) root.get("flow").get("stack");
            stack.insert(0, mapper.readTree("{\"@kind\":\"BattleFrame\",\"step\":\"RESOLVE_RETREATS\",\"awaiting\":\"ATTACKER\","
                    + "\"order\":" + order + ",\"planet\":\"avernus_station\",\"areaIndex\":1,"
                    + "\"attacker\":\"player2\",\"defender\":\"player1\",\"skirmishes\":[],"
                    + "\"pending\":{\"@kind\":\"Retreat\",\"side\":\"ATTACKER\",\"requiredCount\":1},"
                    + "\"battleWideDetector\":[],\"triggeredSplash\":[],\"battleWideBonus\":[],\"guardTokenHealthBonus\":[],"
                    + "\"heroBattleWideBonus\":[],\"mustPlayCardsFirstFaceUp\":null,\"pendingAdaptiveDraw\":null,"
                    + "\"defensiveModuleUsed\":false,\"triggeredCollateralDamage\":[]}"));
            return (GameState) WireCodec.decode(GameState.class, root);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int indexOf(List<Command> commands, java.util.function.Predicate<Command> p) {
        for (int i = 0; i < commands.size(); i++) {
            if (p.test(commands.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The catalog the reported game ran on. ui-browser#71 was played before rulesEngine's BW11 Event
     * cards (58b31f1, {@code SET-BW-009}/{@code SET-BW-065}): its Brood War Event deck was the 70 base
     * cards with {@code SET-BG-060}'s removal counts, so the same seed dealt a different galaxy than
     * it does today. A replay has to shuffle the deck the game actually shuffled, or the journal's
     * first {@code PlacePlanet} names a planet the seat was never dealt.
     */
    private static Catalog asRecorded(Catalog c) {
        Map<EventCardId, EventCardDef> eventCards = new LinkedHashMap<>();
        c.eventCards().forEach((id, def) -> {
            if (def.availability() != ComponentAvailability.BROOD_WAR_ONLY) {
                eventCards.put(id, def);
            }
        });
        return new Catalog(c.cards(), c.units(), c.planets(), c.buildings(), c.workers(), c.transports(), c.bases(),
                c.modules(), c.resourceCards(), c.permanentResources(), eventCards, c.ordersPerRound(),
                c.factionCardPool(), c.eventDeckRemovalCounts(), c.specialVictoryObjectives(), c.factionSheets(),
                c.broodWarFactionSheets(), c.broodWarUnitOverlays(), c.installations(), c.leadershipCards(),
                c.guardTokenComponentLimit(), c.eventDeckRemovalCounts());
    }

    private static Path journal(String name) {
        try {
            return Path.of(BugReportReplayTest.class.getResource("/journals/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
