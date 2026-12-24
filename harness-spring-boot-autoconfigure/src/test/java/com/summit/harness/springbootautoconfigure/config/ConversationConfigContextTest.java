package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.compact.TokenEstimator;
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.model.ModelGateway;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.ExecutionRepository;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.KernelTools;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolRegistry;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentLoopProperties;
import com.summit.runtime.compact.DefaultCompactSummaryApplier;
import com.summit.runtime.compact.DefaultModelCompacter;
import com.summit.runtime.model.DefaultModelGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the construction order of {@link ContextUsageReporter}, {@link ConversationManager} and
 * {@link ToolRegistry}.
 *
 * <p>The registry is assembled from the tool definitions, and one of them is the context-compaction
 * tool whose {@link DefaultModelCompacter} needs both the reporter and the conversation manager.
 * If either component resolves the registry while it is being created, it closes a cycle and the
 * application context fails to start. These tests load the real wiring in the cycle-triggering
 * order so that regression fails here instead of in a host application, and confirm that deferred
 * lookup still resolves tool descriptions once the context is up.</p>
 */
class ConversationConfigContextTest {

    /**
     * Loads the production wiring with a registry that pulls the reporter while it is being built,
     * which is how the host application wires the compaction tool.
     */
    @Test
    void contextLoadsWhenTheToolRegistryNeedsTheReporter() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            // Registered first so the registry is created before the reporter, the order in which
            // an eager lookup inside the reporter factory used to fail.
            context.register(CyclicToolRegistryConfiguration.class);
            context.register(Collaborators.class, ConversationConfig.class);

            context.refresh();

            ContextUsageReporter reporter = context.getBean(ContextUsageReporter.class);
            assertNotNull(context.getBean(ToolRegistry.class), "the registry must be created");

            Execution execution = execution();
            assertTrue(reporter.countInput(execution, execution.getMessages()) > 0);
            assertNotNull(reporter.report(execution));
        }
    }

    /** An application without process-wide tools stays usable: a missing registry is "no tools". */
    @Test
    void reporterWorksWithoutAnyToolRegistry() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(Collaborators.class, ConversationConfig.class);

            context.refresh();

            ContextUsageReporter reporter = context.getBean(ContextUsageReporter.class);
            assertInstanceOf(DefaultCompactSummaryApplier.class, context.getBean(CompactSummaryApplier.class));
            Execution execution = execution();
            assertTrue(reporter.countInput(execution, execution.getMessages()) > 0);
            assertNotNull(reporter.report(execution));
            assertEquals(0, context.getBeansOfType(ToolRegistry.class).size());
        }
    }

    @Test
    void applicationSummaryApplierReplacesTheDefaultBean() {
        CompactSummaryApplier custom = (raw, execution) -> false;
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean("businessSummaryApplier", CompactSummaryApplier.class, () -> custom);
            context.register(Collaborators.class, ConversationConfig.class);
            context.refresh();

            assertEquals(1, context.getBeansOfType(CompactSummaryApplier.class).size());
            assertSame(custom, context.getBean(CompactSummaryApplier.class));
        }
    }

    private static Execution execution() {
        AgentRequest request = AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(List.of(UserMessageEntity.from("hello")))
                        .build())
                .toolSpec(com.summit.core.agent.ToolSpec.builder().toolList(List.of("demo")).build())
                .build();
        return Execution.builder().id("execution-1").agentRequest(request)
                .messages(new ArrayList<>(request.getContextSpec().getContext())).build();
    }

    /** Every collaborator the conversation wiring asks for, stubbed to the cheapest working form. */
    @Configuration(proxyBeanMethods = false)
    static class Collaborators {

        @Bean
        TokenEstimator tokenEstimator() {
            return new CountingTokenEstimator();
        }

        @Bean
        RuntimeEventPublisher runtimeEventPublisher() {
            return new RuntimeEventPublisher(List.of());
        }

        @Bean
        AgentLoopProperties agentLoopProperties() {
            return new AgentLoopProperties();
        }

        @Bean
        ExecutionRepository executionRepository() {
            return new StubExecutionRepository();
        }

        @Bean
        ModelGateway modelGateway() {
            return DefaultModelGateway.withBuiltInBindings(List.of());
        }
    }

    /**
     * Guards the full four-bean cycle:
     * {@code toolRegistry -> contextCompactToolDefinition -> modelCompacter -> conversationManager -> toolRegistry}.
     * Also proves the lazy supplier still resolves the registry when rendering deferred tools at runtime.
     */
    @Test
    void contextLoadsWhenTheToolRegistryCollectsACompactionToolDependingOnModelCompacter() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            // Registered first so the registry is created before the conversation manager, matching
            // the host startup order that triggers an eager ObjectProvider#getIfAvailable cycle.
            context.register(CompactionToolRegistryConfiguration.class);
            context.register(Collaborators.class, ConversationConfig.class);

            context.refresh();

            ToolRegistry registry = context.getBean(ToolRegistry.class);
            assertNotNull(registry.getTool(KernelTools.COMPACT_CONTEXT));
            assertNotNull(registry.getTool("demo_deferred"));

            ConversationManager manager = context.getBean(ConversationManager.class);
            Execution execution = executionWithDeferredTool("demo_deferred");
            manager.startConversation(execution, null, McpToolScope.EMPTY, ignored -> {});

            String dynamicText = execution.getMessages().stream()
                    .filter(UserMessageEntity.class::isInstance)
                    .map(UserMessageEntity.class::cast)
                    .map(UserMessageEntity::text)
                    .filter(text -> text != null && text.contains("## Deferred Tools"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("expected a ## Deferred Tools section in dynamic context"));
            assertTrue(dynamicText.contains("demo_deferred - Deferred sample tool description"),
                    "deferred tool description must be resolved lazily from ToolRegistry: " + dynamicText);
        }
    }

    private static Execution executionWithDeferredTool(String deferredToolName) {
        AgentRequest request = AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(List.of(UserMessageEntity.from("hello")))
                        .build())
                .toolSpec(com.summit.core.agent.ToolSpec.builder()
                        .toolList(List.of("demo"))
                        .deferredTools(List.of(deferredToolName))
                        .build())
                .build();
        return Execution.builder().id("execution-deferred").agentRequest(request)
                .messages(new ArrayList<>(request.getContextSpec().getContext())).build();
    }

    /** Mirrors CommonToolAutoConfiguration + ContextCompactToolAutoConfiguration + a deferred tool. */
    @Configuration(proxyBeanMethods = false)
    static class CompactionToolRegistryConfiguration {

        @Bean
        ToolRegistry toolRegistry(List<ToolDefinition<? extends ToolExecutor>> definitions) {
            return new ToolRegistry(definitions);
        }

        @Bean
        ToolDefinition<DefaultModelCompacter> contextCompactToolDefinition(DefaultModelCompacter compacter) {
            String name = KernelTools.COMPACT_CONTEXT;
            return ToolDefinition.<DefaultModelCompacter>builder()
                    .executor(compacter)
                    .concurrentPolicy(ConcurrentPolicy.SERIAL)
                    .hasSideEffects(true)
                    .id(name)
                    .name(name)
                    .description("Context compression tool")
                    .parametersJsonSchema("{\"type\":\"object\"}")
                    .maxOutput(500)
                    .timeout(30_000L)
                    .build();
        }

        @Bean
        ToolDefinition<ToolExecutor> deferredSampleTool() {
            return ToolDefinition.<ToolExecutor>builder()
                    .executor(ignored -> ToolExecuteResult.success("ok"))
                    .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                    .hasSideEffects(false)
                    .id("demo_deferred")
                    .name("demo_deferred")
                    .description("Deferred sample tool description")
                    .parametersJsonSchema("{\"type\":\"object\"}")
                    .maxOutput(500)
                    .timeout(5_000L)
                    .build();
        }
    }

    /** Mirrors the host application: the registry is built from tools that need the reporter. */
    @Configuration(proxyBeanMethods = false)
    static class CyclicToolRegistryConfiguration {

        @Bean
        ToolRegistry toolRegistry(ObjectProvider<ContextUsageReporter> reporter) {
            ContextUsageReporter usage = reporter.getObject();
            assertNotNull(usage);
            return new ToolRegistry(new ArrayList<ToolDefinition<? extends ToolExecutor>>());
        }
    }

    /** The registry is irrelevant to the guard; only its creation order is. */
    static final class StubExecutionRepository implements ExecutionRepository {

        @Override
        public void save(Execution execution) {
            // Snapshots are irrelevant to the guard.
        }

        @Override
        public Optional<Execution> findById(String executionId) {
            return Optional.empty();
        }

        @Override
        public ExecutionControlSignal register(String executionId) {
            return null;
        }

        @Override
        public void unregister(ExecutionControlSignal signal) {
            // Nothing is registered.
        }

        @Override
        public void requireSuspend(String executionId) {
            // Nothing is running.
        }

        @Override
        public void requireCancel(String executionId) {
            // Nothing is running.
        }
    }

    /** Deterministic estimator: the guard is about wiring, not about tokenization. */
    static final class CountingTokenEstimator implements TokenEstimator {

        @Override
        public int estimateText(String text) {
            return text == null ? 0 : text.length();
        }

        @Override
        public int estimateMessages(List<Message> messages) {
            return messages == null ? 0 : messages.size() * 10;
        }
    }
}
