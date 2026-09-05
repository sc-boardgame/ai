package ai.api;

/**
 * A plan as it crosses the brain ↔ strategist boundary (docs/architecture.md §7.5): the seat, the
 * situation {@code seq} it answers, the call kind, the assumptions the brain checks before using
 * it, the {@link RoundPlan} body, and the provider usage and request id for the journal.
 */
public record Plan(
        String seat,
        long basedOnSeq,
        CallKind callKind,
        Assumptions assumptions,
        RoundPlan plan,
        Usage usage,
        String providerRequestId) {

    public Plan {
        providerRequestId = providerRequestId == null ? "" : providerRequestId;
    }

    /** The key a plan answers: the same as {@link SituationReport#key()} of its situation. */
    public String key() {
        return seat + "#" + basedOnSeq + "#" + callKind.wire();
    }
}
