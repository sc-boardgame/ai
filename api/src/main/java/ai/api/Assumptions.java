package ai.api;

import java.util.List;

/**
 * What a plan assumed about the board when it was computed (docs/architecture.md §5.10): the
 * {@code seq} it was based on, the round, the doctrine in force, a hash of the planets it reasons
 * about (ids, areas, owners of units and bases) and which of our orders were face-down. The plan
 * cache uses the newest plan whose assumptions still hold.
 */
public record Assumptions(
        long basedOnSeq, int round, String doctrine, String planetsHash, List<Placement> ownFaceDownOrders) {

    public Assumptions {
        ownFaceDownOrders = List.copyOf(ownFaceDownOrders);
    }

    /** One of our own order tokens: type and planet. */
    public record Placement(RoundPlan.OrderKind type, String planet) {
    }

    /**
     * Whether a plan with these assumptions may still be acted on in the situation {@code now}
     * describes (docs/architecture.md §5.10): same round, doctrine and planet hash, and every order
     * the plan knew as face-down is still ours this round — face-down or revealed by us
     * ({@code revealedByUs}); a token we placed elsewhere instead means we deviated from the plan
     * and it no longer describes our stack.
     */
    public boolean holdFor(Assumptions now, List<Placement> revealedByUs) {
        if (round != now.round || !doctrine.equals(now.doctrine) || !planetsHash.equals(now.planetsHash)) {
            return false;
        }
        List<Placement> known = new java.util.ArrayList<>(now.ownFaceDownOrders);
        known.addAll(revealedByUs);
        for (Placement p : ownFaceDownOrders) {
            if (!known.remove(p)) {
                return false;
            }
        }
        return true;
    }
}
