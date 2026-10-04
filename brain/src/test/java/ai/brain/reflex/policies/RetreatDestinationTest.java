package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.command.Command;
import engine.state.Frame;
import engine.state.PlanetId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The property behind issue ui-browser#102: a retreat ({@code BTL-BG-300}) goes where the most of
 * the retreating units survive ({@code BTL-BG-310} destroys what the destination cannot hold), and
 * among those, onto a conquest point we do not hold yet whenever one is offered — the retreat takes
 * it for free, where the reflex used to send the unit home to its base area instead.
 */
class RetreatDestinationTest {

    @Test
    void aRetreatKeepsItsUnitsAndTakesAFreeConquestPoint() {
        AtomicInteger retreats = new AtomicInteger();
        AtomicInteger withAFreePoint = new AtomicInteger();
        for (boolean broodWar : new boolean[] {true, false}) {
            for (long seed = 1; seed <= 30; seed++) {
                play(seed, broodWar, retreats, withAFreePoint);
            }
        }
        System.out.printf("retreat choices: %d, with a free conquest point offered: %d%n", retreats.get(), withAFreePoint.get());
        assertTrue(retreats.get() > 0, "no retreat with a choice occurred in any sampled game — the test proves nothing");
    }

    private static void play(long seed, boolean broodWar, AtomicInteger retreats, AtomicInteger withAFreePoint) {
        try {
            Games.playUntil(seed, broodWar, s -> false, 4000, (state, seat, input, memory, decision) -> {
                if (!(decision.command() instanceof Command.Retreat chosen)
                        || !(state.flow().stack().get(0) instanceof Frame.BattleFrame battle)) {
                    return;
                }
                List<Command.Retreat> offered = input.legal().stream()
                        .filter(Command.Retreat.class::isInstance).map(Command.Retreat.class::cast).toList();
                if (offered.size() < 2) {
                    return;
                }
                retreats.incrementAndGet();
                Board b = new Board(input.view(), Games.CATALOG);
                int most = offered.stream().mapToInt(r -> survivors(b, battle, r)).max().orElseThrow();
                assertTrue(survivors(b, battle, chosen) == most,
                        () -> "seed " + seed + ": " + chosen + " keeps " + survivors(b, battle, chosen) + " of its units, another offered retreat " + most);
                boolean freePoint = offered.stream().anyMatch(r -> survivors(b, battle, r) == most && freePoint(b, battle, r));
                if (freePoint) {
                    withAFreePoint.incrementAndGet();
                    assertTrue(freePoint(b, battle, chosen),
                            () -> "seed " + seed + ": " + chosen + " passed up a free conquest point");
                }
            });
        } catch (IllegalStateException stalled) {
            // As in MobilizeLandsOnAnExpansionTest: a seed that stalls on an engine defect of its
            // own still had every retreat before the stall checked.
            if (!stalled.getMessage().startsWith("stalled at")) {
                throw stalled;
            }
        }
    }

    private static PlanetId destination(Board b, Frame.BattleFrame battle, Command.Retreat r) {
        return r.route().flatMap(route -> b.routePlanets(route).stream()
                .filter(p -> !p.equals(battle.planet())).findFirst()).orElse(battle.planet());
    }

    private static int survivors(Board b, Frame.BattleFrame battle, Command.Retreat r) {
        return b.retreatSurvivors(destination(b, battle, r), r.destAreaIndex(), r.units()).size();
    }

    private static boolean freePoint(Board b, Frame.BattleFrame battle, Command.Retreat r) {
        PlanetId planet = destination(b, battle, r);
        return survivors(b, battle, r) > 0 && b.area(planet, r.destAreaIndex()).conquestPoints() > 0
                && !b.controls(b.me(), planet, r.destAreaIndex());
    }
}
