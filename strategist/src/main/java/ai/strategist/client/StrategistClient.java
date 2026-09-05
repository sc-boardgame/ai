package ai.strategist.client;

import ai.api.CallKind;
import ai.api.Plan;
import ai.api.SituationReport;
import java.time.Duration;
import java.util.Optional;

/**
 * The brain's side of the §7.5 API (docs/architecture.md §7.5): post a situation, long-poll one
 * specific plan, or fetch the newest plan of a seat. {@link HttpStrategistClient} talks to the
 * strategist container; {@link InProcessStrategistClient} binds a {@code Scheduler} directly (the
 * arena and tests). Neither ever throws into a decision: failures read as "no plan".
 */
public interface StrategistClient {

    /** Posts a situation; {@code true} when the strategist accepted it (or already knew it). */
    boolean submit(SituationReport report);

    /** Long-polls the plan answering {@code (seat, seq, kind)} for up to {@code timeout}. */
    Optional<Plan> await(String seat, long seq, CallKind kind, Duration timeout);

    /** The newest plan of the seat, regardless of assumptions. */
    Optional<Plan> latest(String seat);

    /** A client with no strategist behind it. */
    StrategistClient NONE = new StrategistClient() {
        @Override
        public boolean submit(SituationReport report) {
            return false;
        }

        @Override
        public Optional<Plan> await(String seat, long seq, CallKind kind, Duration timeout) {
            return Optional.empty();
        }

        @Override
        public Optional<Plan> latest(String seat) {
            return Optional.empty();
        }
    };
}
