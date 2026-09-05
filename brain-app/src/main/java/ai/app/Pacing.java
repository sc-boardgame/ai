package ai.app;

import ai.brain.router.Cluster;

/**
 * Minimum visible thinking time per decision class (docs/architecture.md §5.2): a bot should not
 * blur through a battle faster than a human can read the event log. Milliseconds.
 */
public record Pacing(long mechanicalMs, long tacticalMs, long strategicMs) {

    public static final Pacing OFF = new Pacing(0, 0, 0);
    public static final Pacing BRISK = new Pacing(100, 400, 1000);
    public static final Pacing NORMAL = new Pacing(300, 1200, 3000);

    public static Pacing named(String name) {
        return switch (name == null ? "brisk" : name.toLowerCase()) {
            case "off" -> OFF;
            case "normal" -> NORMAL;
            default -> BRISK;
        };
    }

    public long forCluster(Cluster cluster) {
        return switch (cluster) {
            case SINGLE_CANDIDATE, MECHANICAL, BATTLE_RESOLVE, EXECUTION_REVEAL -> mechanicalMs;
            case PLANNING_PLACE_ORDER, REGROUPING_PLAY_EVENT_CARD, SETUP_CHOOSE_FACTION, SETUP_CHOOSE_LEADERSHIP,
                 SETUP_PLACE_PLANET, SETUP_PLACE_BASE, SETUP_PLACE_Z_AXIS_ROUTE, RESEARCH -> strategicMs;
            default -> tacticalMs;
        };
    }
}
