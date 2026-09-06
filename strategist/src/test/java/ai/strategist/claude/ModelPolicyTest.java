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
    void defaultsAreTheArchitecturesLadder() {
        // §5.6.1: the deep plan on an Opus-class model at high effort, the draft and the battle
        // stance on Sonnet at low effort, the reflection memo on Haiku with no effort at all.
        assertEquals(ModelPolicy.OPUS, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.HIGH, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).effort());
        assertEquals(ModelPolicy.SONNET, ModelPolicy.DEFAULT.forKind(CallKind.DRAFT).model());
        assertEquals(ModelPolicy.Effort.LOW, ModelPolicy.DEFAULT.forKind(CallKind.DRAFT).effort());
        assertEquals(ModelPolicy.HAIKU, ModelPolicy.DEFAULT.forKind(CallKind.REFLECTION).model());
        assertEquals(ModelPolicy.Effort.NONE, ModelPolicy.DEFAULT.forKind(CallKind.REFLECTION).effort());
    }

    @Test
    void anEmptyEnvironmentChangesNothing() {
        assertEquals(ModelPolicy.DEFAULT.calls(), ModelPolicy.fromEnv(Map.of()).calls());
    }

    @Test
    void modelAndEffortAreOverriddenPerKind() {
        ModelPolicy p = ModelPolicy.fromEnv(Map.of(
                "SC_MODEL_DEEP", "claude-sonnet-5",
                "SC_EFFORT_DEEP", "low"));

        assertEquals("claude-sonnet-5", p.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.LOW, p.forKind(CallKind.DEEP).effort());
        // Everything else keeps the default, including the deep call's own timeout and token cap:
        // choosing a cheaper planner must not quietly re-tune the calls nobody asked about.
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.DEEP).timeout(), p.forKind(CallKind.DEEP).timeout());
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.DEEP).maxTokens(), p.forKind(CallKind.DEEP).maxTokens());
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.DRAFT), p.forKind(CallKind.DRAFT));
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.STANCE), p.forKind(CallKind.STANCE));
        assertEquals(ModelPolicy.DEFAULT.forKind(CallKind.REFLECTION), p.forKind(CallKind.REFLECTION));
    }

    @Test
    void effortIsCaseInsensitiveAndTrimmed() {
        // The chart writes whatever the manager stored; a stray space or a capital must not be the
        // difference between a seat that starts and one that does not.
        ModelPolicy p = ModelPolicy.fromEnv(Map.of("SC_EFFORT_STANCE", "  Medium "));
        assertEquals(ModelPolicy.Effort.MEDIUM, p.forKind(CallKind.STANCE).effort());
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
                .withModel(CallKind.DEEP, ModelPolicy.HAIKU)
                .withEffort(CallKind.DEEP, ModelPolicy.Effort.NONE);

        assertEquals(ModelPolicy.HAIKU, changed.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.NONE, changed.forKind(CallKind.DEEP).effort());
        assertEquals(ModelPolicy.OPUS, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).model());
        assertEquals(ModelPolicy.Effort.HIGH, ModelPolicy.DEFAULT.forKind(CallKind.DEEP).effort());
    }

    @Test
    void anUnknownKindIsNamedInTheError() {
        ModelPolicy sparse = new ModelPolicy(Map.of(
                CallKind.DEEP, ModelPolicy.DEFAULT.forKind(CallKind.DEEP)));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> sparse.forKind(CallKind.DRAFT))
                .getMessage().contains("DRAFT"));
    }
}
