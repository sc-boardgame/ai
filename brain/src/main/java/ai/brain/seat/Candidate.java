package ai.brain.seat;

import engine.command.Command;

/** One considered command with the score the choosing policy gave it. */
public record Candidate(Command command, double score) {
}
