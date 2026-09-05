package ai.api;

import java.util.List;

/**
 * The strategist's round plan — the body of the §5.6 {@code RoundPlan} schema
 * (docs/architecture.md §5.6, §5.13). Plays are the primary intent; {@code orders} is the
 * placement the model derived from them. Everything is advice to the lower layers, never a command.
 *
 * <p>This record's components are, one to one, the properties of {@code plan-schema.json}
 * ({@link PlanSchema}); a test pins the two together.
 */
public record RoundPlan(
        List<PlayChoice> plays,
        List<OrderIntent> orders,
        List<String> buildPriorities,
        List<String> researchPriorities,
        Aggression aggression,
        List<AreaRef> holdAreas,
        List<AreaRef> targetAreas,
        List<Posture> postures,
        RetreatPolicy retreatPolicy,
        List<Contingency> contingencies,
        String notes) {

    public RoundPlan {
        plays = List.copyOf(plays);
        orders = List.copyOf(orders);
        buildPriorities = List.copyOf(buildPriorities);
        researchPriorities = List.copyOf(researchPriorities);
        holdAreas = List.copyOf(holdAreas);
        targetAreas = List.copyOf(targetAreas);
        postures = List.copyOf(postures);
        contingencies = List.copyOf(contingencies);
        notes = notes == null ? "" : notes;
    }

    /** A plan that says nothing: what the doctrine's scripted defaults act on. */
    public static RoundPlan empty() {
        return new RoundPlan(List.of(), List.of(), List.of(), List.of(), Aggression.MEDIUM, List.of(), List.of(),
                List.of(), RetreatPolicy.WHEN_OUTNUMBERED, List.of(), "");
    }

    /** One chosen play with its grounding; {@code source} is empty when the play has none. */
    public record PlayChoice(String play, String target, String source, int priority) {
        public PlayChoice {
            source = source == null ? "" : source;
        }
    }

    /** One intended placement; {@code purpose} is free text for the journal and the next report. */
    public record OrderIntent(OrderKind type, String planet, String purpose, StackPreference stackPreference) {
        public OrderIntent {
            purpose = purpose == null ? "" : purpose;
        }
    }

    /** An area by planet id and index. */
    public record AreaRef(String planet, int area) {
    }

    /** The round's intent for one planet (docs/architecture.md §5.12). */
    public record Posture(String planet, PostureKind posture, List<Integer> mustHold) {
        public Posture {
            mustHold = List.copyOf(mustHold);
        }
    }

    public enum OrderKind { BUILD, MOBILIZE, RESEARCH }

    public enum StackPreference { EARLY, LATE, ANY }

    public enum Aggression { LOW, MEDIUM, HIGH }

    public enum PostureKind { CLAIM, FORTRESS, FORWARD, BALANCED }

    public enum RetreatPolicy { NEVER, WHEN_OUTNUMBERED, ALWAYS_TO_BASE }
}
