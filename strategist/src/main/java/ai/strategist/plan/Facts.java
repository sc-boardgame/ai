package ai.strategist.plan;

import java.util.List;
import java.util.Set;

/**
 * What the contingency triggers and surprise detectors read (docs/architecture.md §5.10, §5.11),
 * as plain data derived from the redacted view, the seat memory and the previous view the seat saw
 * — so evaluation is a pure function and testable without an engine. Built by
 * {@code ai.strategist.hard.FactsBuilder}.
 */
public record Facts(
        int round,
        int cycle,
        Set<String> planetsWithEnemyOrders,
        List<Revealed> revealedThisRound,
        Set<String> basesLost,
        Set<String> battlesLost,
        Set<String> battlesWon,
        int cpDeltaVsLeader,
        int endDrawsNear,
        int stage) {

    public Facts {
        planetsWithEnemyOrders = Set.copyOf(planetsWithEnemyOrders);
        revealedThisRound = List.copyOf(revealedThisRound);
        basesLost = Set.copyOf(basesLost);
        battlesLost = Set.copyOf(battlesLost);
        battlesWon = Set.copyOf(battlesWon);
    }

    /** An order revealed this round ({@code EXEC-BG-030}). */
    public record Revealed(String owner, String type, String planet) {
    }

    /** A quiet board: nothing revealed, nothing lost, no enemy tokens. */
    public static Facts quiet(int round, int cycle) {
        return new Facts(round, cycle, Set.of(), List.of(), Set.of(), Set.of(), Set.of(), 0, 0, 1);
    }
}
