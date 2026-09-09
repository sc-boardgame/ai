package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import engine.command.Command;
import engine.state.Frame;
import engine.state.PlanetId;
import engine.state.Unit;
import engine.state.UnitId;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A Move Units step that moves a lone Firebat from one of our planets onto an empty resource area
 * of another where we already hold the only base gains nothing: the sole base owner is dealt an
 * empty area's card anyway ({@code REGR-BG-080}) and keeps it while no enemy enters ({@code
 * REGR-BG-040}), so only conquest points and strategic areas need a unit standing there ({@code
 * REGR-BG-110}, {@code CORE-BG-030}, {@code SPO-BW-035}). The properties: a claim lands only on an
 * area a unit earns something by standing in ({@link Board#standingWorth}), and a unit that alone
 * holds such an area never leaves it for one worth less.
 */
class MobilizeClaimsWhatPaysTest {

    @Test
    void aClaimLandsWhereStandingPaysAndNeverGivesUpMore() {
        AtomicInteger pointlessOffered = new AtomicInteger();
        AtomicInteger vacatingOffered = new AtomicInteger();
        AtomicInteger claims = new AtomicInteger();
        for (long seed : new long[] {1, 2, 3, 5, 8, 11, 13, 17}) {
            for (boolean broodWar : new boolean[] {false, true}) {
                try {
                    play(seed, broodWar, pointlessOffered, vacatingOffered, claims);
                } catch (IllegalStateException stalled) {
                    if (!stalled.getMessage().startsWith("stalled at")) {
                        throw stalled;
                    }
                }
            }
        }
        assertTrue(claims.get() > 0, "no claim move was made — the test proves nothing");
        assertTrue(pointlessOffered.get() > 0, "no move onto a worthless empty area was ever offered — the test proves nothing");
        assertTrue(vacatingOffered.get() > 0, "no move out of a lone-held paying area was ever offered — the test proves nothing");
    }

    private static void play(long seed, boolean broodWar, AtomicInteger pointlessOffered, AtomicInteger vacatingOffered,
                             AtomicInteger claims) {
        Games.playUntil(seed, broodWar, s -> false, 4000, (state, seat, input, memory, decision) -> {
            if (!(Games.topIs(state, Frame.MobilizeFrame.class))) {
                return;
            }
            PlanetId planet = ((Frame.MobilizeFrame) state.flow().stack().get(0)).planet();
            Board b = new Board(input.view(), Games.CATALOG);
            for (Command c : input.legal()) {
                Integer dest = switch (c) {
                    case Command.MoveUnit m -> m.destAreaIndex();
                    case Command.TransportUnit t -> t.destAreaIndex();
                    default -> null;
                };
                if (dest == null) {
                    continue;
                }
                if (b.isEmpty(planet, dest) && b.standingWorth(planet, dest) == 0) {
                    pointlessOffered.incrementAndGet();
                }
                UnitId unit = c instanceof Command.MoveUnit m ? m.unit() : ((Command.TransportUnit) c).unit();
                if (b.isEmpty(planet, dest) && MobilizePolicy.vacatedWorth(b, b.state().units().get(unit)) > 0) {
                    vacatingOffered.incrementAndGet();
                }
            }
            Integer dest = switch (decision.command()) {
                case Command.MoveUnit m -> m.destAreaIndex();
                case Command.TransportUnit t -> t.destAreaIndex();
                default -> null;
            };
            if (dest == null || !b.isEmpty(planet, dest)) {
                return;
            }
            claims.incrementAndGet();
            int worth = b.standingWorth(planet, dest);
            assertTrue(worth > 0, () -> "seed " + seed + (broodWar ? " bw" : "") + ": " + seat + " claimed "
                    + planet.name() + "/" + dest + ", which pays nothing for standing there, via " + decision.command());
            UnitId unit = decision.command() instanceof Command.MoveUnit m ? m.unit() : ((Command.TransportUnit) decision.command()).unit();
            Unit u = b.state().units().get(unit);
            double vacated = MobilizePolicy.vacatedWorth(b, u);
            assertTrue(vacated < worth, () -> "seed " + seed + (broodWar ? " bw" : "") + ": " + seat + " left an area worth "
                    + vacated + " alone-held for " + planet.name() + "/" + dest + " worth " + worth + " via " + decision.command());
        });
    }
}
