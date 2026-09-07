package ai.api;

import java.util.List;
import java.util.Optional;

/**
 * Everything the strategist is told about one situation (docs/architecture.md §7.5, {@code POST
 * /v1/situations}). Every field is already rendered — board text, panels, card texts, scored
 * candidates — so no engine type crosses the boundary and the container is testable with recorded
 * reports. {@code universe} lists the ids a plan may reference; {@link PlanValidator} rejects a plan
 * naming anything else. {@code assumptions} is what a plan computed from this report assumes.
 * {@code memo} is the strategist's own reflection on the round before (a {@code reflection} call's
 * notes), handed back so the next plan can read it; empty until one has been written.
 */
public record SituationReport(
        String gameId,
        String seat,
        long seq,
        CallKind callKind,
        Priority priority,
        long deadlineMs,
        String faction,
        boolean broodWar,
        String phase,
        String board,
        String panels,
        List<CardText> hand,
        List<String> eventCardsHeld,
        String beliefs,
        List<Candidate> candidates,
        ProfileSummary profile,
        Optional<Plan> lastPlan,
        String memo,
        List<Deviation> deviations,
        Budget budget,
        String delta,
        Universe universe,
        Assumptions assumptions) {

    public SituationReport {
        hand = List.copyOf(hand);
        eventCardsHeld = List.copyOf(eventCardsHeld);
        candidates = List.copyOf(candidates);
        deviations = List.copyOf(deviations);
        delta = delta == null ? "" : delta;
        memo = memo == null ? "" : memo;
    }

    /** One card in our hand, with its printed text from the catalog. */
    public record CardText(String id, String name, String text) {
    }

    /** A pre-evaluated option (docs/architecture.md §5.6.2 "Pre-evaluated candidates"). */
    public record Candidate(String command, double score, String note) {
        public Candidate {
            note = note == null ? "" : note;
        }
    }

    /** The seat's policy profile in words (docs/architecture.md §5.8). */
    public record ProfileSummary(String doctrine, String temperament, String persona) {
    }

    /** How the lower layers departed from the last plan (docs/architecture.md §5.6 "Contract"). */
    public record Deviation(Kind kind, String intent, String reason) {
        public enum Kind { ILLEGAL, DOMINATED, ABORTED }
    }

    /** The per-game token budget and what is spent (docs/architecture.md §5.6.1). */
    public record Budget(long tokenCap, long tokensUsed) {
    }

    /** One planet a plan may reference: id, printed name, number of areas, whether we may place an order there. */
    public record PlanetInfo(String id, String name, int areas, boolean placeable) {
    }

    /** The ids a plan may reference, and where in the round we are. */
    public record Universe(List<PlanetInfo> planets, List<String> plays, List<String> players, int round, int cycle) {
        public Universe {
            planets = List.copyOf(planets);
            plays = List.copyOf(plays);
            players = List.copyOf(players);
        }

        public Optional<PlanetInfo> planet(String id) {
            return planets.stream().filter(p -> p.id().equals(id)).findFirst();
        }
    }

    /** The idempotency key of {@code POST /v1/situations}: seat, seq and call kind. */
    public String key() {
        return seat + "#" + seq + "#" + callKind.wire();
    }

    public SituationReport withPriority(Priority p, long deadline) {
        return new SituationReport(gameId, seat, seq, callKind, p, deadline, faction, broodWar, phase, board, panels,
                hand, eventCardsHeld, beliefs, candidates, profile, lastPlan, memo, deviations, budget, delta, universe,
                assumptions);
    }

    public SituationReport withCallKind(CallKind kind) {
        return new SituationReport(gameId, seat, seq, kind, priority, deadlineMs, faction, broodWar, phase, board, panels,
                hand, eventCardsHeld, beliefs, candidates, profile, lastPlan, memo, deviations, budget, delta, universe,
                assumptions);
    }
}
