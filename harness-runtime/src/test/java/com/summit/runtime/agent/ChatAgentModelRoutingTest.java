package com.summit.runtime.agent;

import com.summit.core.agent.AgentRequest;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.RequestModelInvokerFactory;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatAgentModelRoutingTest {
    @Test
    void applicationConfigurationServesRequestsWithoutARevision() {
        var chat = ModelConfig.builder().protocol(ModelProtocol.OPENAI).apiKey("chat-key")
                .modelName("chat-model").build();
        ChatAgent agent = DefaultChatAgent.builder().modelConfig(chat).build();

        assertSame(chat, agent.resolveModelConfig(AgentRequest.builder().build()));
    }

    @Test
    void requestRevisionIsUsedAsIs() {
        var explicit = ModelConfig.builder().protocol(ModelProtocol.ANTHROPIC).baseUrl("http://localhost/v1")
                .apiKey("request-key").modelName("claude-opus-4-6")
                .anthropicOptions(ModelConfig.AnthropicOptions.builder()
                        .thinkingType("enabled").thinkingBudgetTokens(2048).build())
                .maxTokens(4096).build();
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfig(ModelConfig.builder().protocol(ModelProtocol.OPENAI).apiKey("chat-key").build())
                .modelConfigSensitiveDataProvider((id, version) -> explicit).build();

        assertSame(explicit, agent.resolveModelConfig(AgentRequest.builder().modelConfigSpec(spec()).build()));
    }

    /**
     * The protocol selects the implementation, so a revision that leaves it out cannot be completed:
     * filling it in from the model name is the guessing this field exists to remove.
     */
    @Test
    void aRevisionWithoutProtocolIsRejectedInsteadOfGuessed() {
        var protocolLess = ModelConfig.builder().baseUrl("http://localhost/v1").apiKey("key")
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
        AtomicReference<ModelConfig> selected = new AtomicReference<>();
        RequestModelInvokerFactory factory = config -> {
            selected.set(config);
            return new RequestModelInvokerFactory.Selection(command -> null, false);
        };
        ModelConfig config = ModelConfig.builder().protocol(ModelProtocol.OPENAI).baseUrl("http://localhost/v1")
                .apiKey("request-key").modelName("chat-model").maxRetries(3).build();
        ChatAgent selectedAgent = DefaultChatAgent.builder().modelInvokerFactory(factory)
                .modelConfigSensitiveDataProvider((id, version) -> config).build();

        selectedAgent.findSelection(AgentRequest.builder().modelConfigSpec(spec())
                .retryConfig(ModelRetryConfig.builder().enabled(true).build()).build());
        assertEquals(0, selected.get().getMaxRetries());
        assertEquals(3, config.getMaxRetries());

        selectedAgent.findSelection(AgentRequest.builder().modelConfigSpec(spec()).build());
        assertEquals(3, selected.get().getMaxRetries());
    }

    private static SensitiveDataSpec spec() {
        return SensitiveDataSpec.builder().id(31L).version(7).build();
    }
}
