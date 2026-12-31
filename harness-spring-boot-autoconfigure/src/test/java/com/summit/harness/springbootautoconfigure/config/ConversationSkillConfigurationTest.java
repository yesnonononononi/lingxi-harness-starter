package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.compact.TokenEstimator;
import com.summit.core.conf.SkillConfig;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.McpConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.agent.AgentRequest;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.message.Message;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelProtocol;
import com.summit.core.runtime.loop.ExecutionRepository;
import com.summit.core.skill.SkillLoader;
import com.summit.core.skill.SkillResolver;
import com.summit.core.skill.SkillResume;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentLoopProperties;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import com.summit.runtime.compact.RequestCompactModelResolver;
import com.summit.runtime.model.DefaultModelGateway;
import com.summit.runtime.skill.DefaultSkillResolver;
import com.summit.runtime.skill.FileSystemSkillLoader;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConversationSkillConfigurationTest {
    @Test
    void compactionResolvesTheTypedRequestRevisionProvider() {
        try (AnnotationConfigApplicationContext context = context()) {
            context.register(RequestRevisionConfiguration.class);
            context.refresh();
            TextModelConfig compaction = context.getBean(RequestCompactModelResolver.class)
                    .resolve(AgentRequest.builder()
                            .modelConfigSpec(new SensitiveDataSpec(31L, 2)).build())
                    .config();
            assertEquals("https://request.example/v1", compaction.getBaseUrl());
            assertEquals("request-key", compaction.getApiKey());
            // Same protocol as the request it serves: reusing the connection is not rebuilding the wire.
            assertEquals(ModelProtocol.OPENAI, compaction.getProtocol());
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RequestRevisionConfiguration {
        @Bean
        SensitiveDataProvider<ModelConfig> modelRevisions() {
            return (id, version) -> {
                assertEquals(31L, id.longValue());
                assertEquals(2, version);
                return TextModelConfig.builder().baseUrl("https://request.example/v1").apiKey("request-key")
                        .modelName("request-model").protocol(ModelProtocol.OPENAI).reuseModelForCompaction(true).build();
            };
        }

        @Bean
        SensitiveDataProvider<McpConfig> mcpRevisions() {
            return (id, version) -> { throw new AssertionError("MCP revisions cannot resolve model configuration"); };
        }
    }

    @Test
    void defaultResolverIsRegisteredWithoutAnyParsingDependency() {
        try (AnnotationConfigApplicationContext context = context()) {
            context.refresh();
            assertInstanceOf(DefaultSkillResolver.class, context.getBean(SkillResolver.class));
            assertInstanceOf(FileSystemSkillLoader.class, context.getBean(SkillLoader.class));
            assertNotNull(context.getBean(ConversationManager.class));
        }
    }

    @Test
    void customResolverReplacesDefault() {
        try (AnnotationConfigApplicationContext context = context()) {
            SkillResolver custom = path -> new SkillResume("custom", "custom format", path.toString());
            context.registerBean("customResolver", SkillResolver.class, () -> custom);
            context.refresh();
            assertSame(custom, context.getBean(SkillResolver.class));
            assertEquals(1, context.getBeansOfType(SkillResolver.class).size());
        }
    }

    @Test
    void customLoaderReplacesDefault() {
        try (AnnotationConfigApplicationContext context = context()) {
            SkillLoader custom = new SkillLoader() {
                public SkillResolver provideSkillResolver() { return null; }
                public List<SkillResume> load(SkillConfig config) {
                    return List.of(new SkillResume("business", "custom source", "entry"));
                }
            };
            context.registerBean("businessLoader", SkillLoader.class, () -> custom);
            context.refresh();
            assertSame(custom, context.getBean(SkillLoader.class));
            assertEquals(1, context.getBeansOfType(SkillLoader.class).size());
        }
    }

    private AnnotationConfigApplicationContext context() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(TokenEstimator.class, () -> new TokenEstimator() {
            public int estimateText(String text) { return 0; }
            public int estimateMessages(List<Message> messages) { return 0; }
        });
        context.registerBean(AgentConfig.class, () -> AgentConfig.builder().build());
        context.registerBean(RuntimeEventPublisher.class, () -> new RuntimeEventPublisher(List.of()));
        context.registerBean(AgentLoopProperties.class, AgentLoopProperties::new);
        context.registerBean(ModelGateway.class, () -> DefaultModelGateway.withBuiltInBindings(List.of()));
        context.registerBean(ExecutionRepository.class, () -> new InMemoryActiveExecutionRegistry());
        context.register(ConversationConfig.class);
        return context;
    }
}
