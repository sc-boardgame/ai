package ai.strategist.hard;

import java.time.Duration;

/**
 * The graduated response of docs/architecture.md §5.11: the surprise score selects a mode, each
 * with a deadline the Hard seat may block for (bounded further by the thinking clock).
 */
public enum WaitMode {
    /** Mode 0: act from the plan or the matching contingency. */
    ACT(Duration.ZERO),
    /** Mode 1: re-evaluate locally with a larger tactician budget. */
    LOCAL(Duration.ofSeconds(4)),
    /** Mode 2: send an urgent situation report and wait for the draft. */
    DRAFT(Duration.ofSeconds(8)),
    /** Mode 3: wait for a deep plan; the bot is visibly thinking. */
    DEEP(Duration.ofSeconds(30));

    /** Score thresholds: below {@code LOCAL_FROM} act, below {@code DRAFT_FROM} re-evaluate, below {@code DEEP_FROM} wait for a draft. */
    public static final double LOCAL_FROM = 1.5;
    public static final double DRAFT_FROM = 3.0;
    public static final double DEEP_FROM = 6.0;

    private final Duration deadline;

    WaitMode(Duration deadline) {
        this.deadline = deadline;
    }

    public Duration deadline() {
        return deadline;
    }

    public static WaitMode of(double score) {
        if (score < LOCAL_FROM) {
            return ACT;
        }
        if (score < DRAFT_FROM) {
            return LOCAL;
        }
        if (score < DEEP_FROM) {
            return DRAFT;
        }
        return DEEP;
    }

    public boolean waits() {
        return this == DRAFT || this == DEEP;
    }
}
