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

    /**
     * Called once when a Planning Phase has begun and another seat places first: time to think that
     * nobody waits for. {@code input.legal()} is empty. May take as long as a decision may.
     */
    default void prepare(SeatInput input, SeatMemory memory) {
    }

    /** Called when the game is over, with the last view; {@code input.legal()} is empty. */
    default void finish(SeatInput input, SeatMemory memory) {
    }
}
