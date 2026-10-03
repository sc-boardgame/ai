package ai.sim;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.eval.TechnologyFit;
import ai.brain.plan.RankedPlacement;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.Situation;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.Decision;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import ai.playbook.PlaybookOrderPlanner;
import ai.sim.postmortem.JournalReplay;
import ai.tactician.TacticalBot;
import engine.catalog.CardDef;
import engine.catalog.Catalog;
import engine.catalog.CatalogFixtures;
import engine.catalog.ComponentAvailability;
import engine.catalog.EventCardDef;
import engine.command.Command;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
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
        JournalReplay.Game game = JournalReplay.loadServerJournal(journal("ui-browser-71.jsonl"));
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
