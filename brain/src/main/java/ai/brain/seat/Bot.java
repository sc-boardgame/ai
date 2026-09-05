package ai.brain.seat;

import engine.state.PlayerId;

/**
 * A complete player for one seat. {@link #decide} is pure in its inputs plus the bot's own seed:
 * the same {@link SeatInput} and {@link SeatMemory} always yield the same {@link Decision}.
 */
public interface Bot {

    PlayerId seat();

    /**
     * Chooses one of {@code input.legal()}. Must never return a command outside the offered list
     * unless it is a composed payment/resolution the engine's {@code reduce} validates
     * (docs/architecture.md §1.2, §6.1). Never called with an empty list.
     */
    Decision decide(SeatInput input, SeatMemory memory);
}
