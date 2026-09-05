package ai.brain.plan;

import engine.command.Command;
import java.util.Optional;

/** One scored {@code PlaceOrder}, with the playbook play instance it serves if any. */
public record RankedPlacement(Command.PlaceOrder command, double score, Optional<String> playInstance) {

    public RankedPlacement(Command.PlaceOrder command, double score) {
        this(command, score, Optional.empty());
    }
}
