package ai.brain.seat;

import engine.command.Command;
import engine.view.PlayerView;
import java.util.List;

/**
 * Everything a seat is handed for one decision: its redacted view, the commands the engine offers it
 * right now, and the sequence number of the view (the server's {@code seq}, or the arena's command
 * count). A bot never sees more than this — hidden information is redacted upstream by the engine's
 * view projector, so a bot cannot cheat even by accident (docs/architecture.md §2).
 */
public record SeatInput(PlayerView view, List<Command> legal, long seq) {

    public SeatInput {
        legal = List.copyOf(legal);
    }
}
