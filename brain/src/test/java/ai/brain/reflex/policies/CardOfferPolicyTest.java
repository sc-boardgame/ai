package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.fixtures.Edits;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.brain.reflex.ReflexBot;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.CatalogFixtures;
import engine.command.Command;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.LeadershipCardId;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** By rule too, what a card in play offers is taken when it helps: declining was the answer to each of these once. */
class CardOfferPolicyTest {

    private record Offer(Board board, SeatMemory memory, List<Command> legal, Decision taken) {
        boolean has(Class<? extends Command> kind) {
            return legal.stream().anyMatch(kind::isInstance);
        }
    }

    /** Every decision of whole games that offered one of these commands; the engine accepted each answer. */
    private static final List<Offer> OFFERS = play();

    private static List<Offer> play() {
        List<Offer> out = new ArrayList<>();
        for (long seed = 1; seed <= 100; seed++) {
            Games.playUntil(seed, true, _ -> false, Integer.MAX_VALUE, (state, seat, input, memory, d) -> {
                Offer o = new Offer(new Board(input.view(), Games.CATALOG), memory, input.legal(), d);
                if (!o.has(Command.DiscardCombatCards.class) && (o.has(Command.UseWarpGateRelocation.class) || o.has(Command.RespawnHero.class)
                        || o.has(Command.ResearchFreeHeroTechnology.class) || o.has(Command.ChooseHeroRetaliationTarget.class)
                        || o.has(Command.WithdrawCloakedUnit.class))) {
                    out.add(o);
                }
            });
        }
        return out;
    }

    private static List<Offer> offering(Class<? extends Command> kind) {
        List<Offer> out = OFFERS.stream().filter(o -> o.has(kind)).toList();
        assertFalse(out.isEmpty(), "no game offered " + kind.getSimpleName());
        return out;
    }

    @Test
    void whatCostsNothingIsAlwaysTaken() {
        for (Class<? extends Command> kind : List.of(Command.RespawnHero.class, Command.ResearchFreeHeroTechnology.class,
                Command.ChooseHeroRetaliationTarget.class, Command.WithdrawCloakedUnit.class)) {
            assertTrue(offering(kind).stream().allMatch(o -> kind.isInstance(o.taken().command())), kind.getSimpleName());
        }
    }

    @Test
    void theWarpGatesUnitsMoveOnlyWhereTheyAreWorthMore() {
        List<Offer> gate = offering(Command.UseWarpGateRelocation.class);
        assertTrue(gate.stream().anyMatch(o -> o.taken().command() instanceof Command.UseWarpGateRelocation));
        assertTrue(gate.stream().anyMatch(o -> o.taken().command() instanceof Command.DeclineWarpGateRelocation));
        for (Offer o : gate) {
            ThreatMap threats = ThreatMap.forPlayer(o.board(), o.board().me());
            if (o.taken().command() instanceof Command.UseWarpGateRelocation w) {
                assertTrue(CardOfferPolicy.warpValue(o.board(), threats, w) >= 2, w.toString());
            }
            double best = o.taken().candidates().stream().mapToDouble(Candidate::score).max().orElseThrow();
            assertEquals(best, o.taken().candidates().stream().filter(c -> c.command().equals(o.taken().command())).findFirst().orElseThrow().score());
        }
    }

    /** The first position in one of many games where {@code wanted} holds. */
    private static Games.Position at(Predicate<GameState> wanted) {
        for (long seed = 1; seed < 100; seed++) {
            Games.Position p = Games.playUntil(seed, true, wanted);
            if (wanted.test(p.state())) {
                return p;
            }
        }
        throw new AssertionError("no such position");
    }

    private static Command byRule(Games.Position p, PlayerId me) {
        return new ReflexBot(me, Games.CATALOG, PolicyProfile.DEFAULT, 1).decide(p.inputFor(me), p.memories().get(me)).command();
    }

    @Test
    void maelstromKeepsAnAttackOffADarkArchonAndIsKeptOtherwise() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f && f.pendingOrderRevealReactions().stream()
                .anyMatch(p -> Games.ENGINE.legalCommands(s, p).stream().anyMatch(c -> c instanceof Command.UseMaelstromReaction)));
        PlayerId me = at.whoMayAct();
        PlayerId other = me.equals(Games.P1) ? Games.P2 : Games.P1;
        PlanetId planet = at.memories().get(me).lastRevealed().orElseThrow().planet();
        assertInstanceOf(Command.DeclineOrderRevealReaction.class, byRule(at, me), "no Dark Archon to protect");

        Games.Position attacked = Edits.withUnit(at, new Unit(new UnitId(me, CatalogFixtures.PROTOSS_DARK_ARCHON, 0), new UnitLocation.InArea(planet, 0)));
        for (int i = 0; i < 4; i++) {
            attacked = Edits.withUnit(attacked, new Unit(new UnitId(other, CatalogFixtures.PROTOSS_CARRIER, 20 + i), new UnitLocation.InArea(planet, 1)));
        }
        assertInstanceOf(Command.UseMaelstromReaction.class, byRule(attacked, me));
    }

    @Test
    void conclaveFleetLandsOnThePlanetTheMobilizeGoesTo() {
        LeadershipCardId fleet = Games.CATALOG.leadershipCards().entrySet().stream()
                .filter(c -> c.getValue().printedName().equals("Conclave Fleet")).findFirst().orElseThrow().getKey();
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f && f.pendingOrderRevealReactions().stream()
                .anyMatch(p -> s.players().get(p).chosenLeadershipCards().contains(fleet)
                        && s.bases().keySet().stream().anyMatch(b -> b.owner().equals(p)) && s.units().keySet().stream().anyMatch(u -> u.owner().equals(p))));
        PlayerId me = at.whoMayAct();
        // The bots build no unit onto the card, so the test puts one there.
        Unit held = at.state().units().values().stream().filter(u -> u.id().owner().equals(me)).findFirst().orElseThrow();
        Games.Position with = Edits.withUnit(at, held.withLocation(new UnitLocation.HeldOnLeadershipCard(fleet)));
        PlanetId home = at.state().bases().values().stream().filter(b -> b.id().owner().equals(me)).findFirst().orElseThrow().planet();
        PlanetId elsewhere = at.state().planets().keySet().stream()
                .filter(p -> at.state().bases().values().stream().noneMatch(b -> b.id().owner().equals(me) && b.planet().equals(p))).findFirst().orElseThrow();
        assertEquals(home, assertInstanceOf(Command.UseConclaveFleetReaction.class, byRule(revealed(with, me, home), me)).planet());
        assertInstanceOf(Command.DeclineOrderRevealReaction.class, byRule(revealed(with, me, elsewhere), me));
    }

    @Test
    void anEnemyBaseBecomesAnInfestedCommandCenter() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame);
        PlayerId me = at.whoMayAct();
        engine.state.OrderId order = ((Frame.BattleFrame) at.state().flow().stack().get(0)).order();
        Command swap = new Command.UseInfestCommandCenterSwap(me, order, at.state().bases().keySet().iterator().next());
        SeatInput input = new SeatInput(at.inputFor(me).view(), List.of(new Command.DeclineInfestCommandCenterSwap(me, order), swap), 1);
        assertEquals(swap, new ReflexBot(me, Games.CATALOG, PolicyProfile.DEFAULT, 1).decide(input, at.memories().get(me)).command());
    }

    /** As if {@code me} had just revealed a Mobilize there. */
    private static Games.Position revealed(Games.Position p, PlayerId me, PlanetId planet) {
        SeatMemory.RevealedOrder order = new SeatMemory.RevealedOrder(me, OrderType.MOBILIZE, planet, false);
        SeatMemory m = p.memories().get(me);
        return new Games.Position(p.state(), Map.of(me, new SeatMemory(m.seat(), m.round(), m.ownOrders(), m.revealed(),
                m.revealedThisRound().plus(order), m.cards(), m.habits(), m.battles(), m.beforeMoves())), p.commands());
    }
}
