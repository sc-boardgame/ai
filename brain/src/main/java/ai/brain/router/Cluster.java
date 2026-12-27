package ai.brain.router;

/**
 * The decision classes of docs/architecture.md §1.2/§5.3, concrete enough that each maps to one
 * provider chain. Named after the situation, not the command kind, because most situations offer
 * several kinds at once.
 */
public enum Cluster {
    /** Exactly one command is offered — nothing to decide. */
    SINGLE_CANDIDATE,
    /** Only confirm/pass/decline-style commands are offered. */
    MECHANICAL,

    SETUP_CHOOSE_FACTION,
    SETUP_CHOOSE_LEADERSHIP,
    SETUP_PLACE_PLANET,
    SETUP_PLACE_BASE,
    SETUP_PLACE_Z_AXIS_ROUTE,
    SETUP_PLACE_STARTING_FORCES,
    SETUP_PLACE_INSTALLATION,
    /** Desperate Alliance: four of six Event cards for the game ({@code SCEN-BW-410}). */
    SETUP_CHOOSE_EVENT_CARDS,

    PLANNING_PLACE_ORDER,
    PLANNING_DEFEND_ORDER,
    PLANNING_CLOSE_CHOICE,

    EXECUTION_REVEAL,
    EXECUTION_EXECUTE_OR_EVENT,
    EXECUTION_REVEAL_REACTION,

    BUILD_PURCHASES,
    MOBILIZE_MOVE_UNITS,
    DEFEND_MOVE_UNITS,
    RESEARCH,

    BATTLE_START_ABILITIES,
    BATTLE_ARRANGEMENT,
    BATTLE_SUPPORT,
    BATTLE_CARD_PLACEMENT,
    BATTLE_RESOLVE,
    BATTLE_PENDING_CHOICE,
    BATTLE_RETREAT,

    REGROUPING_LEADERSHIP,
    REGROUPING_PLAY_EVENT_CARD,
    REGROUPING_STRATEGY_CHOICE,
    /**
     * A Stage III Leadership card's own decision at Regrouping Step 5 ({@code LEAD-BW-050}): place
     * Tactical Mastery's conquest-point tokens, Scorched Earth Policy's free units, Psi-Disruptor's
     * planet and its retreats, Return To Aiur's transports, Ultimate Sacrifice's wipe.
     */
    REGROUPING_LEADERSHIP_EFFECT,
    DISCARD_TO_HAND_LIMIT,
    REGROUPING_CHOICE,

    HERO_RETALIATION,
    VOLUNTARY_DESTRUCTION,
    /** A command-kind set no router rule recognises (engine drift): the reflex defaults apply. */
    UNKNOWN
}
