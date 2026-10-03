package ai.playbook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.plan.RankedPlacement;
import ai.brain.profile.PolicyProfile;
import ai.brain.profile.Temperament;
import ai.brain.reflex.Situation;
import ai.brain.router.DecisionRouter;
import ai.brain.seat.DecisionRng;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.command.Command;
import engine.state.Frame;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Position tests for the playbook (docs/implementation-plan.md A1.6): plays are found where their
 * preconditions hold, and the expansion play's Build comes out below its Mobilize.
 */
class PlaybookTest {

    private static Situation situation(Games.Position pos, PlayerId actor, SeatMemory memory) {
        SeatInput in = pos.inputFor(actor);
        return new Situation(DecisionRouter.classify(in.view(), in.legal()), in, memory,
                new Board(in.view(), Games.CATALOG), PolicyProfile.DEFAULT, DecisionRng.of(1, actor, in.seq()));
    }

    @Test
    void everyPlayHasOrdersAndRules() {
        for (Play play : Playbook.ALL) {
            assertFalse(play.orders().isEmpty(), play.name());
            assertFalse(play.rules().isEmpty(), play.name());
            assertEquals(play, Playbook.byName(play.name()).orElseThrow());
        }
        // The expansion play's Build (index 0) must stay below its Mobilize (index 1).
        assertEquals(1, Playbook.EXPAND_FOUND_BASE.orders().get(0).mustStayBelow());
        assertEquals(Play.Timing.EARLY, Playbook.EXPAND_FOUND_BASE.orders().get(0).timing());
        assertEquals(Play.Timing.LATE, Playbook.EXPAND_FOUND_BASE.orders().get(1).timing());
    }

    @Test
    void firstPlanningOffersEconomyAndTechOnTheHomePlanetAndAnExpansionOverTheTransport() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        List<PlayInstance> plays = PlayFinder.find(s.board(), s.memory(), Temperament.BALANCED);
        PlanetId home = s.board().basesOf(actor).get(0).planet();
        assertTrue(plays.stream().anyMatch(p -> p.play() == Playbook.ECONOMY_TURN && p.target().equals(home)));
        assertTrue(plays.stream().anyMatch(p -> p.play() == Playbook.TECH_UP && p.target().equals(home)));
        // GAL-BG-140: the starting transport sits on a route from home, so the planet across it is an expansion target.
        assertTrue(plays.stream().anyMatch(p -> p.play() == Playbook.EXPAND_FOUND_BASE && p.source().equals(Optional.of(home))),
                () -> "no expansion found in " + plays.stream().map(PlayInstance::id).toList());
    }

    @Test
    void expansionPlacesBuildFirstThenMobilizeOnTop() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        PlayInstance expansion = PlayFinder.find(s.board(), s.memory(), Temperament.BALANCED).stream()
                .filter(p -> p.play() == Playbook.EXPAND_FOUND_BASE)
                .max(Comparator.comparingDouble(PlayInstance::worth)).orElseThrow();
        PlanetId target = expansion.target();
        PlaybookOrderPlanner planner = new PlaybookOrderPlanner();

        // Cycle 1, nothing placed: the Build on the target is a top-ranked placement labelled with the play.
        List<RankedPlacement> ranked = planner.rank(s, s.offered(Command.PlaceOrder.class));
        RankedPlacement build = ranked.stream()
                .filter(r -> r.command().type() == OrderType.BUILD && r.command().planet().equals(target))
                .findFirst().orElseThrow();
        assertEquals(Optional.of(expansion.id()), build.playInstance());
        RankedPlacement mobilizeNow = ranked.stream()
                .filter(r -> r.command().type() == OrderType.MOBILIZE && r.command().planet().equals(target))
                .findFirst().orElseThrow();
        assertTrue(build.score() > mobilizeNow.score(), "Build first: " + build + " vs " + mobilizeNow);

        // After the Build is placed for that play, the Mobilize on the same planet is what the play wants next.
        SeatMemory withBuild = s.memory()
                .afterCommand(build.command())
                .withPlayInstance(target, OrderType.BUILD, expansion.id());
        Situation later = new Situation(s.context(), s.input(), withBuild, s.board(), s.profile(), s.rng());
        List<RankedPlacement> ranked2 = planner.rank(later, s.offered(Command.PlaceOrder.class));
        RankedPlacement top = ranked2.stream().max(Comparator.comparingDouble(RankedPlacement::score)).orElseThrow();
        assertEquals(OrderType.MOBILIZE, top.command().type());
        assertEquals(target, top.command().planet());
        assertEquals(Optional.of(expansion.id()), top.playInstance());
    }

    /**
     * ui-browser#88: with our own Mobilize already on the expansion target (placed with no Build
     * below it), the play's Build would land on top and execute first ({@code PLAN-BG-080}), before
     * any unit arrives to found a base ({@code BLD-BG-120}). The planner must not offer it as the
     * play's step, and must rank it below the placement it would have topped.
     */
    @Test
    void expansionBuildIsNotPlacedOverOurOwnMobilize() {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        PlayInstance expansion = PlayFinder.find(s.board(), s.memory(), Temperament.BALANCED).stream()
                .filter(p -> p.play() == Playbook.EXPAND_FOUND_BASE)
                .max(Comparator.comparingDouble(PlayInstance::worth)).orElseThrow();
        PlanetId target = expansion.target();
        PlaybookOrderPlanner planner = new PlaybookOrderPlanner();
        List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
        Command.PlaceOrder mobilize = offered.stream()
                .filter(c -> c.type() == OrderType.MOBILIZE && c.planet().equals(target) && !c.special())
                .findFirst().orElseThrow();
        assertFalse(PlayFinder.wouldCoverLaterStep(expansion, expansion.steps().get(0), s.memory()));

        SeatMemory withMobilize = s.memory().afterCommand(mobilize);
        assertTrue(PlayFinder.wouldCoverLaterStep(expansion, expansion.steps().get(0), withMobilize));
        Situation later = new Situation(s.context(), s.input(), withMobilize, s.board(), s.profile(), s.rng());
        List<RankedPlacement> ranked = planner.rank(later, offered);
        RankedPlacement build = best(ranked, OrderType.BUILD, target);
        assertEquals(Optional.empty(), build.playInstance(), "the Build no longer serves " + expansion.id());
        RankedPlacement top = ranked.stream().max(Comparator.comparingDouble(RankedPlacement::score)).orElseThrow();
        assertFalse(top.command().type() == OrderType.BUILD && top.command().planet().equals(target),
                () -> "the Build over our own Mobilize still ranks first: " + top);
    }

    /**
     * Issue ui-browser#69: under Brood War the planner reached for the gold Build and the gold
     * Mobilize of an expansion in the opening round, where {@code SPO-BW-035}'s Special Order Pool
     * has no room for either. Both tokens could only be traded for an Event card, so the units
     * never arrived and no base was founded. Both steps must come out as ordinary tokens.
     */
    @Test
    void broodWarExpansionUsesOrdinaryTokensWhileThePoolHasNoRoom() {
        Games.Position pos = Games.playUntil(11, true, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        Situation s = situation(pos, actor, pos.memories().get(actor));
        assertEquals(0, s.board().specialOrderPoolRoom());
        PlayInstance expansion = PlayFinder.find(s.board(), s.memory(), Temperament.BALANCED).stream()
                .filter(p -> p.play() == Playbook.EXPAND_FOUND_BASE)
                .max(Comparator.comparingDouble(PlayInstance::worth)).orElseThrow();
        PlanetId target = expansion.target();
        PlaybookOrderPlanner planner = new PlaybookOrderPlanner();
        List<Command.PlaceOrder> offered = s.offered(Command.PlaceOrder.class);
        assertTrue(offered.stream().anyMatch(c -> c.special() && c.planet().equals(target)),
                "SPO-BW-025 offers the gold token even with no pool room — the planner must decline it");

        // Cycle 1: the play's Build on the target, as the ordinary token.
        RankedPlacement build = best(planner.rank(s, offered), OrderType.BUILD, target);
        assertFalse(build.command().special(), "the expansion's Build must not spend a gold token");

        // Cycle 2: with that Build placed, the play's Mobilize — also ordinary.
        SeatMemory withBuild = s.memory().afterCommand(build.command())
                .withPlayInstance(target, OrderType.BUILD, expansion.id());
        Situation later = new Situation(s.context(), s.input(), withBuild, s.board(), s.profile(), s.rng());
        RankedPlacement mobilize = best(planner.rank(later, offered), OrderType.MOBILIZE, target);
        assertFalse(mobilize.command().special(), "the expansion's Mobilize must not spend a gold token");
    }

    /** The highest-scored placement of {@code type} on {@code planet}, gold or ordinary. */
    private static RankedPlacement best(List<RankedPlacement> ranked, OrderType type, PlanetId planet) {
        return ranked.stream()
                .filter(r -> r.command().type() == type && r.command().planet().equals(planet))
                .max(Comparator.comparingDouble(RankedPlacement::score)).orElseThrow();
    }

    @Test
    void timingFitPrefersEarlyThenLate() {
        assertTrue(PlaybookOrderPlanner.timingFit(Play.Timing.EARLY, 1) > PlaybookOrderPlanner.timingFit(Play.Timing.EARLY, 4));
        assertTrue(PlaybookOrderPlanner.timingFit(Play.Timing.LATE, 4) > PlaybookOrderPlanner.timingFit(Play.Timing.LATE, 1));
        assertEquals(1.0, PlaybookOrderPlanner.timingFit(Play.Timing.ANY, 2));
    }
}
