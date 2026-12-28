package ai.brain.seat;

import engine.view.RedactedEvent;
import java.util.Optional;
import org.pcollections.PVector;
import org.pcollections.TreePVector;

/**
 * What {@code T} was before each move that can still be undone ({@code VAR-BG-150}), the last move last.
 * {@code UndoPointSet} leads the events of such a move. Immutable.
 */
public record BeforeMoves<T>(PVector<T> earlier) {

    public static <T> BeforeMoves<T> none() {
        return new BeforeMoves<>(TreePVector.empty());
    }

    /** @param now what {@code T} is before {@code event} */
    public BeforeMoves<T> afterEvent(RedactedEvent event, T now) {
        return switch (event) {
            case RedactedEvent.UndoPointSet _ -> new BeforeMoves<>(earlier.plus(now));
            case RedactedEvent.UndoPointsCleared _ -> none();
            case RedactedEvent.MoveUndone _ when !earlier.isEmpty() -> new BeforeMoves<>(earlier.minus(earlier.size() - 1));
            default -> this;
        };
    }

    /** What {@code event} brings back, if it undoes a move this seat has seen being made. */
    public Optional<T> broughtBack(RedactedEvent event) {
        return event instanceof RedactedEvent.MoveUndone && !earlier.isEmpty() ? Optional.of(earlier.get(earlier.size() - 1)) : Optional.empty();
    }
}
