package ai.app;

import java.io.IOException;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Waiting for the game server to answer, before the seat is played (docs/architecture.md §7.2).
 *
 * <p>A seat is handed to a bot from the manager's game page, which allows it while the game is
 * still being provisioned — so this pod is routinely created before the game server it plays at
 * has a ready endpoint, and the first request is refused outright. That is an ordinary few seconds
 * of an ordinary deployment, not a misconfiguration, and dying on it turns a short wait into
 * {@code CrashLoopBackOff}: the kubelet's back-off grows to five minutes, so a bot that could have
 * joined in twenty seconds sits out the first part of the game.
 *
 * <p>Only <em>transient</em> failures are retried — an {@link IOException}, which is what a refused
 * connection, a dropped one and a 5xx all arrive as. A refused seat token or a seat that is not in
 * the game's roster is an {@link IllegalStateException} and is left to propagate: no amount of
 * waiting fixes it, and crashing is how somebody finds out.
 */
final class Startup {

    /** The step being retried — {@code SeatClient::bootstrap}. */
    interface Attempt {
        void run() throws IOException, InterruptedException;
    }

    /** {@code Thread::sleep}, taken as a parameter so a test does not spend the wait. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** The first pause between attempts; it doubles up to {@link #MAX_RETRY_MILLIS}. */
    static final long FIRST_RETRY_MILLIS = 500L;

    /** The ceiling on that back-off: long enough to be cheap, short enough to join promptly. */
    static final long MAX_RETRY_MILLIS = 5_000L;

    private Startup() {
    }

    /**
     * Runs {@code attempt} until it succeeds or {@code budget} is spent, backing off between tries.
     *
     * <p>The budget bounds the <em>whole</em> wait, not one attempt: once it is spent the last
     * failure is rethrown with what was tried, so a game server that is genuinely never coming
     * still ends as a failed pod with a reason on it rather than an endless wait. A budget of zero
     * or less means "try once", which is the old behaviour and what a test of it asks for.
     */
    static void awaitGame(Attempt attempt, Duration budget, LongSupplier nanoTime, Sleeper sleeper, Consumer<String> log)
            throws IOException, InterruptedException {
        long deadline = nanoTime.getAsLong() + Math.max(0L, budget.toNanos());
        long pause = FIRST_RETRY_MILLIS;
        int attempts = 0;
        while (true) {
            attempts++;
            try {
                attempt.run();
                if (attempts > 1) {
                    log.accept("ai-brain: the game answered on attempt " + attempts);
                }
                return;
            } catch (IOException notYet) {
                long left = deadline - nanoTime.getAsLong();
                if (left <= 0) {
                    throw new IOException("the game server did not answer within " + budget.toSeconds()
                            + "s (" + attempts + " attempt" + (attempts == 1 ? "" : "s") + "); last failure: "
                            + notYet, notYet);
                }
                if (attempts == 1) {
                    // Once, not once per attempt: the point is to say why the pod is up but idle,
                    // and a line every half second would bury it.
                    log.accept("ai-brain: the game server is not answering yet (" + notYet
                            + "); retrying for up to " + budget.toSeconds() + "s");
                }
                sleeper.sleep(Math.min(pause, Duration.ofNanos(left).toMillis() + 1));
                pause = Math.min(pause * 2, MAX_RETRY_MILLIS);
            }
        }
    }
}
