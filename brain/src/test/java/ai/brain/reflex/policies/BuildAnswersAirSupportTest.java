package ai.brain.reflex.policies;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.board.Board;
import ai.brain.fixtures.Games;
import ai.brain.reflex.ReflexBot;
import ai.brain.profile.PolicyProfile;
import ai.brain.seat.Candidate;
import ai.brain.seat.SeatInput;
import engine.command.Command;
import engine.state.BuildStep;
import engine.state.Frame;
import engine.state.GameState;
import engine.state.ModuleType;
import engine.state.PlayerId;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/**
 * {@code MOD-BG-060}, {@code MOD-BW-140}: the Offensive module does nothing until an enemy base in
 * reach is closed to our transports, and then nothing else gets us there.
 */
class BuildAnswersAirSupportTest {

    @Test
    void theOffensiveModuleComesFirstWhereAirSupportIsInTheWay() {
        int[] compared = {0};
        for (long seed = 1; seed <= 30 && compared[0] < 3; seed++) {
            Games.playUntil(seed, true, s -> compared[0] >= 3, 1500, (state, seat, input, memory, decision) -> {
                if (!(state.flow().stack().get(0) instanceof Frame.BuildFrame frame) || frame.step() != BuildStep.UPGRADES
                        || score(decision.candidates(), true).isEmpty()) {
                    return;
                }
                PlayerId enemy = seat.equals(Games.P1) ? Games.P2 : Games.P1;
                Board before = new Board(input.view(), Games.CATALOG);
                boolean closed = BuildPolicy.closedBaseInReach(before);
                GameState shielded = Games.withModule(state, enemy, ModuleType.AIR_SUPPORT);
                Board b = new Board(Games.ENGINE.viewFor(shielded, seat), Games.CATALOG);
                if (closed || !BuildPolicy.closedBaseInReach(b)) {
                    return;
                }
                assertTrue(score(decision.candidates(), true).getAsDouble() <= score(decision.candidates(), false).orElse(99));
                var now = new ReflexBot(seat, Games.CATALOG, PolicyProfile.DEFAULT, 1).decide(
                        new SeatInput(b.view(), Games.ENGINE.legalCommands(shielded, seat), input.seq()), memory);
                assertEquals(BuildPolicy.OFFENSIVE_NEEDED, score(now.candidates(), true).getAsDouble(), 0.6);
                assertTrue(score(now.candidates(), true).getAsDouble() > score(now.candidates(), false).orElse(0), now.candidates().toString());
                compared[0]++;
            });
        }
        assertTrue(compared[0] > 0, "no Build among the seeds could buy the module");
    }

    /** The best score of the Offensive module, or of every other module. */
    private static OptionalDouble score(List<Candidate> candidates, boolean offensive) {
        return candidates.stream().filter(c -> c.command() instanceof Command.PurchaseBuildingOrModule p
                && p.upgrade() instanceof Command.PurchaseBuildingOrModule.Upgrade.Module m
                && (m.id().type() == ModuleType.OFFENSIVE) == offensive).mapToDouble(Candidate::score).max();
    }
}
