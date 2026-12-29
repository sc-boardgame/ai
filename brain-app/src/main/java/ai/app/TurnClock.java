package ai.app;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * What the game's turn timer leaves this seat, from the clocks the server sends after every change.
 * Without a turn timer, or with a server that sends no clocks, there is no limit.
 */
final class TurnClock {

    /** The part of a turn that is kept for making the moves, and the most of it. */
    private static final int KEPT = 3;
    private static final Duration MOST_KEPT = Duration.ofSeconds(15);
    /** So long after a move the clocks may still be those from before it. */
    private static final Duration SETTLED = Duration.ofMillis(400);

    /** @param left empty while the clock stands still; it is full or nearly so when it starts */
    private record Reading(Optional<Duration> left, Duration limit, int extensions, long atNanos) {
    }

    private final String seat;
    private final LongSupplier nanoTime;
    private volatile Optional<Reading> reading = Optional.empty();
    private volatile Optional<Long> movedAt = Optional.empty();

    TurnClock(String seat, LongSupplier nanoTime) {
        this.seat = seat;
        this.nanoTime = nanoTime;
    }

    /** @param clocks as {@code GET /api/clocks} describes them */
    void update(JsonNode clocks) {
        Optional<Reading> now = Optional.empty();
        if (clocks.path("turn").isObject()) {
            for (JsonNode s : clocks.path("seats")) {
                if (seat.equals(s.path("player").textValue())) {
                    JsonNode left = s.path("leftMs");
                    now = Optional.of(new Reading(left.isNumber() ? Optional.of(Duration.ofMillis(left.longValue())) : Optional.empty(),
                            Duration.ofMillis(s.path("limitMs").longValue()), s.path("extensions").intValue(), nanoTime.getAsLong()));
                }
            }
        }
        reading = now;
    }

    /** This seat has just made a move, which may fill its clock. */
    void moved() {
        movedAt = Optional.of(nanoTime.getAsLong());
    }

    /** How long to wait until the clocks take the last move into account. */
    Duration unsettled() {
        return reading.flatMap(r -> movedAt).map(at -> notNegative(SETTLED.minusNanos(nanoTime.getAsLong() - at))).orElse(Duration.ZERO);
    }

    /** How long the seat can think, extensions included, and still make its moves in time; empty without a limit. */
    Optional<Duration> toThink() {
        return reading.map(r -> notNegative(left(r).plus(r.limit().multipliedBy(r.extensions())).minus(kept(r))));
    }

    /** Whether the turn has come so far that its moves should follow each other at once. */
    boolean hurries() {
        return reading.map(r -> left(r).compareTo(kept(r)) < 0).orElse(false);
    }

    private Duration left(Reading r) {
        return r.left().map(left -> notNegative(left.minusNanos(nanoTime.getAsLong() - r.atNanos()))).orElse(r.limit());
    }

    private static Duration kept(Reading r) {
        Duration part = r.limit().dividedBy(KEPT);
        return part.compareTo(MOST_KEPT) < 0 ? part : MOST_KEPT;
    }

    private static Duration notNegative(Duration d) {
        return d.isNegative() ? Duration.ZERO : d;
    }
}
