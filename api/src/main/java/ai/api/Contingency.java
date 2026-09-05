package ai.api;

/** "If {@code trigger}, then {@code then}" — a precomputed strategic branch (docs/architecture.md §5.10). */
public record Contingency(Trigger trigger, Directive then) {
}
