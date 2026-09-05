package ai.strategist.hard;

import ai.brain.seat.SeatMemory;
import ai.strategist.plan.Facts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Derives the {@link Facts} the contingency triggers read (docs/architecture.md §5.10) from the
 * current {@link Snapshot}, the previous one and the seat memory: bases lost and battles decided
 * are diffs of the two snapshots (a battle is lost when our units vanished from a planet where
 * enemies remain, won when theirs did); the rest is read off the current view.
 */
public final class FactsBuilder {

    private FactsBuilder() {
    }

    public static Facts facts(Snapshot now, Optional<Snapshot> previous, SeatMemory memory) {
        Set<String> basesLost = new HashSet<>();
        Set<String> battlesLost = new HashSet<>();
        Set<String> battlesWon = new HashSet<>();
        if (previous.isPresent()) {
            Snapshot prev = previous.get();
            for (String p : prev.ownBasePlanets()) {
                if (!now.ownBasePlanets().contains(p)) {
                    basesLost.add(p);
                }
            }
            for (String p : prev.ownUnits().keySet()) {
                int ownBefore = prev.ownUnits().getOrDefault(p, 0);
                int enemyBefore = prev.enemyUnits().getOrDefault(p, 0);
                int ownNow = now.ownUnits().getOrDefault(p, 0);
                int enemyNow = now.enemyUnits().getOrDefault(p, 0);
                if (ownBefore > 0 && enemyBefore > 0) {
                    if (ownNow == 0 && enemyNow > 0) {
                        battlesLost.add(p);
                    } else if (enemyNow == 0 && ownNow > 0) {
                        battlesWon.add(p);
                    }
                }
            }
        }
        List<Facts.Revealed> revealed = new ArrayList<>();
        for (SeatMemory.RevealedOrder r : memory.revealedThisRound()) {
            revealed.add(new Facts.Revealed(r.owner().leader(), r.type().name(), r.planet().name()));
        }
        int ours = now.conquestPoints().getOrDefault(memory.seat().leader(), 0);
        int leader = now.conquestPoints().entrySet().stream()
                .filter(e -> !e.getKey().equals(memory.seat().leader()))
                .mapToInt(e -> e.getValue()).max().orElse(0);
        return new Facts(now.round(), memory.ownOrders().size() + 1, now.enemyOrderPlanets(), revealed, basesLost, battlesLost,
                battlesWon, leader - ours, now.endDrawsNear(), now.stage());
    }
}
