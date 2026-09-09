package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.seat.Candidate;
import engine.catalog.BuildingDef;
import engine.catalog.UnitType;
import engine.command.Command;
import engine.state.Frame;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A Raynor seat with a base on Hydrax — whose conquest area and strategic area both take flying
 * units only ({@code UNIT-BW-015}) — raised its Barracks to level 3 and never bought a Starport,
 * so neither area was ever its. A building is worth the units it newly unlocks ({@code
 * UNIT-BG-040}); every level scored the same flat six before. The properties: while a flyers-only
 * area on a base planet of ours is unheld, a level that unlocks a flyer outranks one that unlocks
 * only ground units, and a level that unlocks nothing new (none is offered in the sampled games,
 * so that clause is checked but not required to occur) outranks nothing that does.
 */
class BuildGoesForFlyersTest {

    @Test
    void aBuildingIsWorthTheUnitsItUnlocks() {
        AtomicInteger flyerChoices = new AtomicInteger();
        AtomicInteger deadLevels = new AtomicInteger();
        for (long seed = 1; seed <= 40; seed++) {
            try {
                play(seed, flyerChoices, deadLevels);
            } catch (IllegalStateException stalled) {
                if (!stalled.getMessage().startsWith("stalled at")) {
                    throw stalled;
                }
            }
        }
        assertTrue(flyerChoices.get() > 0, "no Build ever offered a flyer-unlocking level beside a ground one with a flyers-only area waiting");
    }

    private static void play(long seed, AtomicInteger flyerChoices, AtomicInteger deadLevels) {
        Games.playUntil(seed, true, s -> false, 4000, (state, seat, input, memory, decision) -> {
            if (!(state.flow().stack().get(0) instanceof Frame.BuildFrame frame) || frame.step() != engine.state.BuildStep.UPGRADES) {
                return;
            }
            Board b = new Board(input.view(), Games.CATALOG);
            Candidate bestFlyer = null;
            Candidate bestGround = null;
            Candidate bestDead = null;
            Candidate bestLive = null;
            for (Candidate c : decision.candidates()) {
                if (!(c.command() instanceof Command.PurchaseBuildingOrModule p)
                        || !(p.upgrade() instanceof Command.PurchaseBuildingOrModule.Upgrade.Building bl)) {
                    continue;
                }
                BuildingDef def = Games.CATALOG.buildings().get(bl.id());
                boolean unlocksNew = def.unlocksUnits().stream().anyMatch(u -> !b.canBuildUnitType(seat, u));
                boolean unlocksFlyer = def.unlocksUnits().stream()
                        .anyMatch(u -> !b.canBuildUnitType(seat, u) && b.def(u).type() == UnitType.FLYING);
                if (!unlocksNew) {
                    bestDead = better(bestDead, c);
                } else {
                    bestLive = better(bestLive, c);
                    if (unlocksFlyer) {
                        bestFlyer = better(bestFlyer, c);
                    } else {
                        bestGround = better(bestGround, c);
                    }
                }
            }
            if (bestDead != null && bestLive != null) {
                deadLevels.incrementAndGet();
                Candidate dead = bestDead;
                Candidate live = bestLive;
                assertTrue(live.score() > dead.score(), () -> "seed " + seed + ": " + dead + " outranks " + live);
            }
            if (bestFlyer != null && bestGround != null && BuildPolicy.unclaimedFlyerOnlyWorthAnywhere(b) > 0) {
                flyerChoices.incrementAndGet();
                Candidate flyer = bestFlyer;
                Candidate ground = bestGround;
                assertTrue(flyer.score() > ground.score(), () -> "seed " + seed + ": with a flyers-only area waiting, "
                        + ground + " outranks " + flyer);
            }
        });
    }

    private static Candidate better(Candidate a, Candidate b) {
        return a == null || b.score() > a.score() ? b : a;
    }
}
