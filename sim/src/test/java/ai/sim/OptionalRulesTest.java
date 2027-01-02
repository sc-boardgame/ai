package ai.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.router.Cluster;
import engine.state.Variant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** Whole games with every optional rule and game mode: no refused command, nobody stuck. */
class OptionalRulesTest {

    private static final Arena ARENA = new Arena();

    private record Game(int players, boolean broodWar, Variant... variants) {
        boolean byElimination() {
            return List.of(variants).contains(Variant.GALACTIC_CONQUEST) || List.of(variants).contains(Variant.SURVIVAL);
        }

        @Override
        public String toString() {
            return players + " players, " + (broodWar ? "Brood War, " : "base game, ") + List.of(variants);
        }
    }

    @TestFactory
    Stream<DynamicTest> everyOptionIsPlayed() {
        return Stream.of(
                new Game(2, true, Variant.GALACTIC_CONQUEST),
                new Game(4, false, Variant.TEAM_PLAY),
                new Game(4, true, Variant.TEAM_PLAY, Variant.GALACTIC_CONQUEST),
                new Game(4, true, Variant.TEAM_PLAY, Variant.TEAMS_CHOOSE_FACTIONS),
                new Game(3, true, Variant.RANDOMIZED_FACTIONS, Variant.MORE_STARTING_PLANET_TOKENS),
                new Game(2, true, Variant.DISPOSABLE_SPECIAL_ORDERS),
                new Game(3, true, Variant.LARGER_GALAXY),
                new Game(2, true, Variant.NO_LEADERSHIP_CARDS),
                new Game(2, true, Variant.SURVIVAL),
                new Game(4, true, Variant.SURVIVAL, Variant.TEAM_PLAY),
                new Game(2, true, Variant.SURVIVAL, Variant.FASTER_SURVIVAL),
                new Game(4, true, Variant.QUEST_FOR_URAJ_AND_KHALIS),
                new Game(3, true, Variant.EYE_OF_THE_STORM),
                new Game(4, true, Variant.EYE_OF_THE_STORM),
                new Game(5, true, Variant.EYE_OF_THE_STORM),
                new Game(6, true, Variant.EYE_OF_THE_STORM),
                new Game(2, true, Variant.DESPERATE_ALLIANCE),
                new Game(3, true, Variant.TRUMP_CARD)
        ).map(game -> DynamicTest.dynamicTest(game.toString(), () -> {
            List<String> played = new ArrayList<>();
            for (long seed = 1; seed <= 3; seed++) {
                GameRecord r = ARENA.play(Arena.Config.of(game.players(), seed, game.broodWar()).with(game.variants()),
                        ReflexFactory.standard());
                played.add("seed " + seed + ": " + r.outcome() + " after " + r.rounds() + " rounds, "
                        + r.resolution().map(v -> v.kind().name()).orElse("-") + " " + r.winners() + " " + r.stallFrame().orElse(""));
                assertEquals(List.of(), r.rejections(), played::toString);
                assertTrue(r.journal().stream().noneMatch(d -> d.cluster() == Cluster.UNKNOWN), played::toString);
                // Two equal sides can fight for ever where only elimination wins, so the step cap may end such a game.
                assertTrue(r.finished() || game.byElimination() && r.outcome() == GameRecord.Outcome.STEP_CAP, played::toString);
            }
            System.out.println(game + ": " + played);
        }));
    }
}
