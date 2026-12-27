package ai.strategist.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.CallKind;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The model and effort policy, and the environment it is built from — which is how one seat's own
 * choices in the manager's web UI reach this container.
 */
class ModelPolicyTest {

    @Test
    void thePlanAndItsRepairShareAModelAndTheRepairThinksLess() {
        assertEquals(ModelPolicy.OPUS, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.MEDIUM, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).effort());
        assertEquals(ModelPolicy.OPUS, ModelPolicy.DEFAULT.forKind(CallKind.REPAIR).model());
        assertEquals(ModelPolicy.Effort.LOW, ModelPolicy.DEFAULT.forKind(CallKind.REPAIR).effort());
    }

    @Test
    void anEmptyEnvironmentChangesNothing() {
        assertEquals(ModelPolicy.DEFAULT.calls(), ModelPolicy.fromEnv(Map.of()).calls());
    }

    @Test
    void modelAndEffortAreOverriddenPerKind() {
        ModelPolicy p = ModelPolicy.fromEnv(Map.of(
                "SC_MODEL_DEEP", "claude-sonnet-5-6",
                "SC_EFFORT_DEEP", "low"));

        assertEquals("claude-sonnet-5-6", p.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.LOW, p.forKind(CallKind.DEEP).effort());
        // The call keeps its own timeout and token cap.
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.DEEP).timeout(), p.forKind(CallKind.DEEP).timeout());
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.DEEP).maxTokens(), p.forKind(CallKind.DEEP).maxTokens());
        // The model holds for the repair too, or the repair could not read the plan's prompt cache; its effort is its own.
        assertEquals("claude-sonnet-5-6", p.forKind(CallKind.REPAIR).model());
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.REPAIR).effort(), p.forKind(CallKind.REPAIR).effort());
        assertEquals("claude-haiku-5-5", ModelPolicy.fromEnv(Map.of("SC_MODEL_DEEP", "claude-sonnet-5-6",
                "SC_MODEL_REPAIR", "claude-haiku-5-5")).forKind(CallKind.REPAIR).model());
    }

    @Test
    void whatIsChosenForThePlanHoldsForEveryThought() {
        ModelPolicy p = ModelPolicy.fromEnv(Map.of("SC_MODEL_DEEP", "claude-sonnet-5-6", "SC_EFFORT_DEEP", "high"));
        for (CallKind kind : CallKind.values()) {
            assertEquals("claude-sonnet-5-6", p.forKind(kind).model());
            assertEquals(kind == CallKind.REPAIR ? ModelPolicy.Effort.LOW : ModelPolicy.Effort.HIGH, p.forKind(kind).effort());
        }
    }

    @Test
    void effortIsCaseInsensitiveAndTrimmed() {
        // The chart writes whatever the manager stored; a stray space or a capital must not be the
        // difference between a seat that starts and one that does not.
        ModelPolicy p = ModelPolicy.fromEnv(Map.of("SC_EFFORT_REPAIR", "  Medium "));
        assertEquals(ModelPolicy.Effort.MEDIUM, p.forKind(CallKind.REPAIR).effort());
    }

    @Test
    void blankValuesAreIgnoredRatherThanApplied() {
        // An unset chart value renders as an empty string, and "" is not a model id.
        ModelPolicy p = ModelPolicy.fromEnv(Map.of("SC_MODEL_DEEP", "  ", "SC_EFFORT_DEEP", ""));
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.DEEP), p.forKind(CallKind.DEEP));
    }

    @Test
    void anUnknownEffortFailsLoudlyInsteadOfSpendingAtHigh() {
        // A seat asked to think less and told nothing would keep spending at HIGH, and the bill is
        // the only place that would show it.
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> ModelPolicy.fromEnv(Map.of("SC_EFFORT_DEEP", "maximum")));
        assertTrue(thrown.getMessage().contains("SC_EFFORT_DEEP"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("maximum"), thrown.getMessage());
    }

    @Test
    void withModelAndWithEffortLeaveTheOriginalAlone() {
        ModelPolicy changed = ModelPolicy.DEFAULT
                .withModel(CallKind.DEEP, "claude-haiku-5-5")
                .withEffort(CallKind.DEEP, ModelPolicy.Effort.NONE);

        assertEquals("claude-haiku-5-5", changed.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.NONE, changed.forKind(CallKind.DEEP).effort());
        assertEquals(ModelPolicy.OPUS, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.MEDIUM, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).effort());
    }

    @Test
    void anUnknownKindIsNamedInTheError() {
        ModelPolicy sparse = new ModelPolicy(Map.of(
                CallKind.DEEP, ModelPolicy.DEFAULT.forKind(CallKind.DEEP)));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> sparse.forKind(CallKind.REPAIR))
                .getMessage().contains("REPAIR"));
    }
}
