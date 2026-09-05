package ai.brain.profile;

import engine.state.OrderType;
import java.util.List;
import java.util.Map;

/**
 * What the seat pushes for (docs/architecture.md §5.8): an order-mix prior for Planning and a
 * priority ordering over playbook plays by name. Data, not code paths; the playbook module resolves
 * the play names.
 */
public enum Doctrine {
    CP_RACE(
            Map.of(OrderType.BUILD, 0.40, OrderType.MOBILIZE, 0.40, OrderType.RESEARCH, 0.20),
            List.of("CLAIM_AREAS", "EXPAND_FOUND_BASE", "ASSAULT", "REINFORCE", "ECONOMY_TURN", "BLOCK", "TECH_UP", "EVACUATE")),
    ECONOMY_BOOM(
            Map.of(OrderType.BUILD, 0.55, OrderType.MOBILIZE, 0.25, OrderType.RESEARCH, 0.20),
            List.of("ECONOMY_TURN", "EXPAND_FOUND_BASE", "CLAIM_AREAS", "TECH_UP", "REINFORCE", "BLOCK", "ASSAULT", "EVACUATE")),
    SPECIAL_VICTORY_RUSH(
            Map.of(OrderType.BUILD, 0.40, OrderType.MOBILIZE, 0.45, OrderType.RESEARCH, 0.15),
            List.of("EXPAND_FOUND_BASE", "CLAIM_AREAS", "ASSAULT", "REINFORCE", "ECONOMY_TURN", "BLOCK", "TECH_UP", "EVACUATE")),
    TURTLE(
            Map.of(OrderType.BUILD, 0.50, OrderType.MOBILIZE, 0.20, OrderType.RESEARCH, 0.30),
            List.of("REINFORCE", "ECONOMY_TURN", "CLAIM_AREAS", "TECH_UP", "BLOCK", "EXPAND_FOUND_BASE", "EVACUATE", "ASSAULT")),
    DENIAL(
            Map.of(OrderType.BUILD, 0.30, OrderType.MOBILIZE, 0.50, OrderType.RESEARCH, 0.20),
            List.of("BLOCK", "ASSAULT", "CLAIM_AREAS", "REINFORCE", "EXPAND_FOUND_BASE", "ECONOMY_TURN", "TECH_UP", "EVACUATE"));

    private final Map<OrderType, Double> orderMix;
    private final List<String> playPriorities;

    Doctrine(Map<OrderType, Double> orderMix, List<String> playPriorities) {
        this.orderMix = Map.copyOf(orderMix);
        this.playPriorities = List.copyOf(playPriorities);
    }

    /** Prior weight of each order type in a Planning phase. */
    public double orderMix(OrderType type) {
        return orderMix.getOrDefault(type, 0.1);
    }

    /** Play names, highest priority first. */
    public List<String> playPriorities() {
        return playPriorities;
    }

    /** Position of a play in the priority list as a weight in {@code (0, 1]}; unknown plays get 0.1. */
    public double playWeight(String play) {
        int i = playPriorities.indexOf(play);
        return i < 0 ? 0.1 : 1.0 - (double) i / (playPriorities.size() + 1);
    }
}
