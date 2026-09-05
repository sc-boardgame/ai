package ai.strategist.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.api.PlanSchema;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The SDK request is shaped as §5.6.1 says, checked without a network. */
class SdkTransportTest {

    @Test
    void paramsCarrySchemaEffortThinkingAndACachedSystemPrefix() {
        ClaudeRequest req = new ClaudeRequest(ModelPolicy.OPUS, ModelPolicy.Effort.HIGH, true, "PREFIX", "USER",
                PlanSchema.text(), 8000, Duration.ofSeconds(45));
        MessageCreateParams p = SdkTransport.params(req);
        assertEquals(ModelPolicy.OPUS, p.model().asString());
        assertEquals(8000, p.maxTokens());
        OutputConfig output = p.outputConfig().orElseThrow();
        assertEquals(OutputConfig.Effort.HIGH, output.effort().orElseThrow());
        String schema = output.format().orElseThrow().schema().toString();
        assertTrue(schema.contains("contingencies"), schema);
        assertTrue(!schema.contains("$schema"), "the meta-schema declaration is not sent");
        assertTrue(p.thinking().isPresent());
        assertTrue(p.system().isPresent());
        String system = p.system().get().toString();
        assertTrue(system.contains("PREFIX") && system.contains("ephemeral"), system);
        assertEquals(1, p.messages().size());
    }

    @Test
    void haikuReflectionSendsNeitherEffortNorThinkingNorAnEmptySystem() {
        ClaudeRequest req = new ClaudeRequest(ModelPolicy.HAIKU, ModelPolicy.Effort.NONE, false, "", "USER",
                PlanSchema.text(), 1500, Duration.ofSeconds(15));
        MessageCreateParams p = SdkTransport.params(req);
        assertTrue(p.outputConfig().orElseThrow().effort().isEmpty());
        assertTrue(p.thinking().isEmpty());
        assertTrue(p.system().isEmpty());
    }
}
