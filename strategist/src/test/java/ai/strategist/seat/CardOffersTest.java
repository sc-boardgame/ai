package ai.strategist.seat;

import static ai.strategist.seat.EventCardsInPlayTest.play;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Edits;
import ai.brain.fixtures.Games;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionRouter;
import ai.strategist.seat.EventCardsInPlayTest.Played;
import engine.command.Command;
import engine.state.BattleStep;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.LeadershipCardId;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** What a Leadership card or a technology in play offers outside battles is put to the strategist, and his answer is what happens. */
class CardOffersTest {

    /** The first position like this in one of many Brood War games: only that expansion has such cards. */
    private static Games.Position at(Predicate<GameState> wanted) {
        for (long seed = 1; seed < 100; seed++) {
            Games.Position p = Games.playUntil(seed, true, wanted);
            if (wanted.test(p.state())) {
                return p;
            }
        }
        throw new AssertionError("no such position");
    }

    /** Somebody has this to decide, and nothing of the phase before it. */
    private static Predicate<GameState> regrouping(Function<Frame.RegroupingFrame, Set<PlayerId>> pending, Class<? extends Command> kind) {
        return s -> s.flow().stack().get(0) instanceof Frame.RegroupingFrame f && pending.apply(f).stream().anyMatch(p -> offers(s, p, kind)
                && DecisionRouter.classify(Games.ENGINE.viewFor(s, p), Games.ENGINE.legalCommands(s, p)).cluster() == Cluster.REGROUPING_CHOICE);
    }

    private static boolean offers(GameState s, PlayerId p, Class<? extends Command> kind) {
        return Games.ENGINE.legalCommands(s, p).stream().anyMatch(kind::isInstance);
    }

    private static PlayerId whoIsOffered(Games.Position at, Class<? extends Command> kind) {
        return at.state().flow().turnOrder().stream().filter(p -> offers(at.state(), p, kind)).findFirst().orElseThrow();
    }

    private static String text(Played p) {
        return p.client().questions.get(0).question().text();
    }

    @Test
    void theWarpGate() {
        Games.Position at = at(regrouping(Frame.RegroupingFrame::pendingWarpGateRelocationChoices, Command.UseWarpGateRelocation.class));
        PlayerId me = whoIsOffered(at, Command.UseWarpGateRelocation.class);
        Played moved = play(at, me, "Move them to ");
        Command.UseWarpGateRelocation used = assertInstanceOf(Command.UseWarpGateRelocation.class, moved.decision().command());
        UnitLocation.InArea gate = (UnitLocation.InArea) at.state().units().get(used.units().iterator().next()).location();
        assertTrue(text(moved).contains("Your units at the Warp Gate in " + gate.planet().name() + "/" + gate.areaIndex()), text(moved));
        assertInstanceOf(Command.DeclineWarpGateRelocation.class, play(at, me, "They stay").decision().command());
    }

    @Test
    void aHerosPlaceAndHisReturn() {
        Games.Position placed = at(regrouping(Frame.RegroupingFrame::pendingHeroPlacements, Command.PlaceHero.class));
        assertInstanceOf(Command.PlaceHero.class, play(placed, whoIsOffered(placed, Command.PlaceHero.class), "At ").decision().command());
        Games.Position back = at(regrouping(Frame.RegroupingFrame::pendingHeroRespawn, Command.RespawnHero.class));
        PlayerId me = whoIsOffered(back, Command.RespawnHero.class);
        assertInstanceOf(Command.RespawnHero.class, play(back, me, "At ").decision().command());
        assertInstanceOf(Command.DeclineHeroRespawn.class, play(back, me, "Not this round").decision().command());
    }

    @Test
    void kerrigansFreeTechnology() {
        Games.Position at = at(regrouping(Frame.RegroupingFrame::pendingFreeHeroResearch, Command.ResearchFreeHeroTechnology.class));
        PlayerId me = whoIsOffered(at, Command.ResearchFreeHeroTechnology.class);
        Played taken = play(at, me, "Take them");
        assertInstanceOf(Command.ResearchFreeHeroTechnology.class, taken.decision().command());
        assertTrue(text(taken).contains("Psionic Storm and Cloaking: Gain +2 attack"), text(taken));
        assertInstanceOf(Command.DeclineFreeHeroTechnology.class, play(at, me, "Leave them").decision().command());
    }

    @Test
    void whatGantrithorTakesAlong() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.HeroRetaliationFrame f
                && offers(s, f.player(), Command.ChooseHeroRetaliationTarget.class));
        PlayerId me = whoIsOffered(at, Command.ChooseHeroRetaliationTarget.class);
        PlayerId other = me.equals(Games.P1) ? Games.P2 : Games.P1;
        assertInstanceOf(Command.ChooseHeroRetaliationTarget.class, play(at, me, other.leader() + "'s ").decision().command());
        assertInstanceOf(Command.DeclineHeroRetaliation.class, play(at, me, "None").decision().command());
    }

    @Test
    void whatZeratulDoesIsSpelledOut() {
        Games.Position begun = at(s -> s.flow().stack().get(0) instanceof Frame.BattleFrame f && f.step() == BattleStep.START_OF_BATTLE_ABILITIES);
        PlayerId me = begun.whoMayAct();
        Games.Position at = Edits.withZeratulInBattle(begun, me);
        Played used = play(at, me, "Use your hero's ability. Zeratul: ");
        assertInstanceOf(Command.UseHeroStartOfBattleAbility.class, used.decision().command());
        assertTrue(used.client().questions.get(0).question().options().stream().anyMatch(o -> o.contains("must destroy one of his ground units")));
    }

    @Test
    void maelstromIsAskedAboutOnlyWithADarkArchonOnThePlanet() {
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f
                && f.pendingOrderRevealReactions().stream().anyMatch(p -> offers(s, p, Command.UseMaelstromReaction.class)));
        PlayerId me = whoIsOffered(at, Command.UseMaelstromReaction.class);
        PlanetId planet = at.memories().get(me).lastRevealed().orElseThrow().planet();
        // Without one he has nothing to gain, and is not kept waiting for an answer.
        assertInstanceOf(Command.DeclineOrderRevealReaction.class, unasked(at, me));
        UnitId archon = new UnitId(me, engine.catalog.CatalogFixtures.PROTOSS_DARK_ARCHON, 0);
        Games.Position with = Edits.withUnit(at, new Unit(archon, new UnitLocation.InArea(planet, 0)));
        Played used = play(with, me, "Maelstrom");
        assertInstanceOf(Command.UseMaelstromReaction.class, used.decision().command());
        assertTrue(text(used).contains("reveals his MOBILIZE on " + planet.name()), text(used));
        assertInstanceOf(Command.DeclineOrderRevealReaction.class, play(with, me, "Do nothing").decision().command());
    }

    private static Command unasked(Games.Position at, PlayerId me) {
        PlanSeat seat = new PlanSeat(me, Games.CATALOG, 11, (r, patience) -> {
            throw new AssertionError(r.question().text());
        }, "g", java.time.Duration.ofSeconds(60));
        return seat.decide(at.inputFor(me), at.memories().get(me)).command();
    }

    @Test
    void theUnitsOnConclaveFleetMayLand() {
        LeadershipCardId fleet = Games.CATALOG.leadershipCards().entrySet().stream()
                .filter(c -> c.getValue().printedName().equals("Conclave Fleet")).findFirst().orElseThrow().getKey();
        Games.Position at = at(s -> s.flow().stack().get(0) instanceof Frame.ExecutionFrame f && f.pendingOrderRevealReactions().stream()
                .anyMatch(p -> s.players().get(p).chosenLeadershipCards().contains(fleet) && s.bases().values().stream().anyMatch(b -> b.id().owner().equals(p))
                        && s.units().keySet().stream().anyMatch(u -> u.owner().equals(p))));
        PlayerId me = whoIsOffered(at, Command.DeclineOrderRevealReaction.class);
        Unit held = at.state().units().values().stream().filter(u -> u.id().owner().equals(me)).findFirst().orElseThrow();
        Games.Position with = Edits.withUnit(at, held.withLocation(new UnitLocation.HeldOnLeadershipCard(fleet)));
        Command.UseConclaveFleetReaction used = assertInstanceOf(Command.UseConclaveFleetReaction.class, play(with, me, "Land ").decision().command());
        assertEquals(Set.of(held.id()), Set.copyOf(used.units()));
        assertInstanceOf(Command.DeclineOrderRevealReaction.class, play(with, me, "Do nothing").decision().command());
    }
}
