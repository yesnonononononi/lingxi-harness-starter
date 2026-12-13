package com.summit.runtime.agent;

import com.summit.core.agent.AgentRequest;
import com.summit.core.conf.AnthropicOptions;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.model.ModelProtocol;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatAgentModelRoutingTest {
    /**
     * The framework owns no application-level model, so a run that names none has nothing to run on:
     * silently borrowing a model from configuration is the coupling this contract removes.
     */
    @Test
    void aRequestWithoutARevisionIsRejectedInsteadOfBorrowingOne() {
        ChatAgent agent = DefaultChatAgent.builder().build();

        var error = assertThrows(IllegalStateException.class,
                () -> agent.resolveModelConfig(AgentRequest.builder().build()));
        assertTrue(error.getMessage().contains("modelConfigSpec"));
    }

    @Test
    void requestRevisionIsUsedAsIs() {
        TextModelConfig explicit = TextModelConfig.builder().protocol(ModelProtocol.ANTHROPIC).baseUrl("http://localhost/v1")
                .apiKey("request-key").modelName("claude-opus-4-6")
                .anthropicOptions(AnthropicOptions.builder()
                        .thinkingType("enabled").thinkingBudgetTokens(2048).build())
                .maxTokens(4096).build();
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfigSensitiveDataProvider((id, version) -> explicit).build();

        assertSame(explicit, agent.resolveModelConfig(AgentRequest.builder().modelConfigSpec(spec()).build()));
    }

    /**
     * The protocol selects the implementation, so a revision that leaves it out cannot be completed:
     * filling it in from the model name is the guessing this field exists to remove.
     */
    @Test
    void aRevisionWithoutProtocolIsRejectedInsteadOfGuessed() {
        TextModelConfig protocolLess = TextModelConfig.builder().baseUrl("http://localhost/v1").apiKey("key")
                .modelName("claude-opus-4-6").stream(true).build();
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfigSensitiveDataProvider((id, version) -> protocolLess).build();

        var error = assertThrows(IllegalArgumentException.class,
                () -> agent.resolveModelConfig(AgentRequest.builder().modelConfigSpec(spec()).build()));
        assertEquals("A request-level model configuration must state its protocol: OPENAI or ANTHROPIC",
                error.getMessage());
    }

    @Test
    void runtimeRetryOwnershipDisablesSdkRetriesWithoutChangingTheStoredConfig() {
        TextModelConfig config = TextModelConfig.builder().protocol(ModelProtocol.OPENAI).baseUrl("http://localhost/v1")
                .apiKey("request-key").modelName("chat-model").maxRetries(3).build();
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfigSensitiveDataProvider((id, version) -> config).build();

        TextModelConfig withRuntimeRetries = agent.invocationConfig(AgentRequest.builder().modelConfigSpec(spec())
                .retryConfig(ModelRetryConfig.builder().enabled(true).build()).build());
        assertEquals(0, withRuntimeRetries.getMaxRetries());
        assertEquals(3, config.getMaxRetries());

        TextModelConfig withoutRuntimeRetries = agent.invocationConfig(
                AgentRequest.builder().modelConfigSpec(spec()).build());
        assertEquals(3, withoutRuntimeRetries.getMaxRetries());
    }

    private static SensitiveDataSpec spec() {
        return SensitiveDataSpec.builder().id(31L).version(7).build();
    }
}
