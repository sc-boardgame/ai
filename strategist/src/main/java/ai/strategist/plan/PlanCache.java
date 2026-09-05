package ai.strategist.plan;

import ai.api.Assumptions;
import ai.api.CallKind;
import ai.api.Plan;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The versioned plan cache of one seat (docs/architecture.md §5.10): every plan that arrives is a
 * new version; {@link #current} answers the newest version whose assumptions still hold for the
 * situation at hand, else empty (the doctrine's scripted defaults take over). Which decisions
 * consumed which version is tracked for the journal ({@link #markUsed}), so a replay can
 * reconstruct the exact plan the seat acted on at every {@code seq}.
 */
public final class PlanCache {

    /** One stored plan: its version number, the plan, and the {@code seq}s of the decisions that used it. */
    public record Version(int version, Plan plan, List<Long> usedBy) {
        public Version {
            usedBy = List.copyOf(usedBy);
        }

        public boolean everUsed() {
            return !usedBy.isEmpty();
        }
    }

    private final List<Version> versions = new ArrayList<>();
    private final List<List<Long>> uses = new ArrayList<>();

    public synchronized Version store(Plan plan) {
        Version v = new Version(versions.size() + 1, plan, List.of());
        versions.add(v);
        uses.add(new ArrayList<>());
        return v;
    }

    /**
     * The newest plan whose assumptions hold for {@code now} — {@code revealedByUs} are our orders
     * already revealed this round, which a plan may have assumed face-down.
     */
    public synchronized Optional<Version> current(Assumptions now, List<Assumptions.Placement> revealedByUs) {
        for (int i = versions.size() - 1; i >= 0; i--) {
            if (versions.get(i).plan().assumptions().holdFor(now, revealedByUs)) {
                return Optional.of(snapshot(i));
            }
        }
        return Optional.empty();
    }

    /** The newest plan regardless of assumptions (a restarted brain's fallback). */
    public synchronized Optional<Version> latest() {
        return versions.isEmpty() ? Optional.empty() : Optional.of(snapshot(versions.size() - 1));
    }

    /** The plan answering one specific situation, if it has arrived. */
    public synchronized Optional<Plan> byKey(String seat, long seq, CallKind kind) {
        for (int i = versions.size() - 1; i >= 0; i--) {
            Plan p = versions.get(i).plan();
            if (p.seat().equals(seat) && p.basedOnSeq() == seq && p.callKind() == kind) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    public synchronized void markUsed(int version, long seq) {
        uses.get(version - 1).add(seq);
    }

    public synchronized List<Version> versions() {
        List<Version> out = new ArrayList<>();
        for (int i = 0; i < versions.size(); i++) {
            out.add(snapshot(i));
        }
        return out;
    }

    public synchronized int size() {
        return versions.size();
    }

    private Version snapshot(int i) {
        return new Version(versions.get(i).version(), versions.get(i).plan(), uses.get(i));
    }
}
