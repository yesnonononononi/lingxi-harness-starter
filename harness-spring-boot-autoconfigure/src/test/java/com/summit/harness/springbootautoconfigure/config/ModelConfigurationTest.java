package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.conversation.message.TokenUsageEntity;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextSqueezeRequest;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolRegistry;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentLoopProperties;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.loop.BoundaryChecker;
import com.summit.harness.net.openai.OpenAiTokenizer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelConfigurationTest {

    private final ModelConfiguration configuration = new ModelConfiguration();

    @Test
    void tokenizerCountsOnlyWhitelistedRegisteredToolsInTheContextBudget() {
        var estimator = assertInstanceOf(OpenAiTokenizer.class, configuration.tokenEstimator());
        var conversations = new ConversationConfig();
        var tokenizer = conversations.tokenizer(estimator);
        var allowed = tool("lookup", "Search the workspace for a matching project file.");
        var hidden = tool("hidden", "A different private capability.");
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("toolRegistry", new ToolRegistry(List.of(allowed, hidden)));
        List<Message> messages = List.of(UserMessageEntity.from("Find the config"));
        int messagesOnly = tokenizer.count(messages);
        int withLookup = tokenizer.count(messages, List.of(allowed));
        assertTrue(withLookup > messagesOnly, "the whitelisted tool is billed on top of the messages");
        assertTrue(tokenizer.count(messages, List.of(allowed, hidden)) > withLookup);
        var config = AgentConfig.builder().build();
        var reporter = conversations.contextUsageReporter(tokenizer,
                conversations.contextEventPublisher(List.of()),
                new AgentLoopProperties(), beans.getBeanProvider(ToolRegistry.class));
        var visibleExecution = Execution.create(AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(messages)
                        .contextWindow(ContextWindow.builder().inputTokens(withLookup).build())
                        .build())
                .toolSpec(com.summit.core.agent.ToolSpec.builder().toolList(List.of("lookup")).build()).build(), "test");
        var hiddenExecution = Execution.create(AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(messages)
                        .contextWindow(ContextWindow.builder().inputTokens(withLookup).build())
                        .build())
                .build(), "test");
        assertEquals(withLookup, reporter.report(visibleExecution).tokenCount());
        assertEquals(tokenizer.count(messages, List.of()), reporter.report(hiddenExecution).tokenCount(),
                "an empty whitelist exposes no tools, so no tool definition is billed");
        var manager = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        var checker = new BoundaryChecker(config, tokenizer, manager, null, null, reporter, null);
        assertEquals(ContextSqueezeRequest.prune(), checker.shouldSqueezeContext(TokenUsageEntity.empty(), visibleExecution, true));
        assertEquals(ContextSqueezeRequest.none(), checker.shouldSqueezeContext(TokenUsageEntity.empty(), hiddenExecution, true));
    }

    private ToolDefinition<?> tool(String name, String description) {
        return ToolDefinition.builder().id(name).name(name).description(description).maxOutput(64).timeout(5L)
                .parametersJsonSchema("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}")
                .executor(ignored -> ToolExecuteResult.success("ok")).build();
    }
}
