package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.compact.TokenEstimator;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.Tokenizer;
import com.summit.core.conf.ModelBehavior;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.compact.CompactInputCustomizer;
import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.api.ConversationTranscriptSink;
import com.summit.core.conversation.event.AgentEventPublisher;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.event.ContextListener;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.runtime.AgentStreamListener;
import com.summit.core.model.ModelGateway;
import com.summit.core.prompt.PromptAssembler;
import com.summit.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.ExecutionRepository;
import com.summit.core.skill.SkillLoader;
import com.summit.core.skill.SkillResolver;
import com.summit.core.tool.ToolRegistry;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentLoopProperties;
import com.summit.runtime.compact.*;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.conversation.section.ContextSectionProvider;
import com.summit.runtime.conversation.section.ContextSectionRegistry;
import com.summit.runtime.prompt.SystemPromptAssembler;
import com.summit.runtime.skill.DefaultSkillResolver;
import com.summit.runtime.skill.FileSystemSkillLoader;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

@AutoConfiguration
public class ConversationConfig {
    /**
     * No prompt is supplied here.
     *
     * <p>The framework holds no system prompt of its own: the text a model is given comes from
     * {@code AgentRequest.contextSpec.systemPrompt}, which the application fills. A framework-level default was
     * the one place the prompt could be changed without the application noticing, and it turned
     * "what prompt is this run using" into a question about configuration files rather than about
     * the request.</p>
     */
    /**
     * The manager is the owner of the message list, so it is also the publisher of the facts about
     * that list: it is handed the context surface and reports through it. That is why this bean
     * depends on {@code ContextEventPublisher} — a {@code ContextListener} must not depend on
     * {@code ConversationManager} in turn, or the two beans form a cycle (put {@code @Lazy} on the
     * listener's dependency if it genuinely needs the manager).
     *
     * <p>Dynamic-context sections: the built-in ones are the default list, and any
     * {@link ContextSectionProvider} bean is appended to it. A provider for a kind already in the
     * list replaces it, so an application swaps a built-in section by declaring its own rather than
     * asking the framework for a flag.</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ConversationManager conversationManager(List<ContextAttachmentProvider> contextAttachmentProviders,
                                                   ObjectProvider<ConversationTranscriptSink> conversationTranscriptSink,
                                                   ObjectProvider<PromptAssembler> promptAssembler,
                                                   SkillLoader skillLoader,
                                                   Tokenizer tokenizer,
                                                   ObjectProvider<ContextEventPublisher> contextEventPublisher,
                                                   ObjectProvider<ContextSectionProvider> contextSectionProviders,
                                                   ObjectProvider<ToolRegistry> toolRegistry) {
        List<ContextSectionProvider> sections = new ArrayList<>(ContextSectionRegistry.defaults().providers());
        contextSectionProviders.orderedStream().forEach(sections::add);
        return DefaultConversationManager.builder()
                .tokenizer(tokenizer)
                .conversationTranscriptSink(conversationTranscriptSink.getIfAvailable())
                .contextAttachmentProvider(ContextAttachmentProvider.compose(contextAttachmentProviders))
                .promptAssemblerFactory(() -> promptAssembler.getIfAvailable(SystemPromptAssembler::new))
                .skillLoader(skillLoader)
                .contextEventPublisher(contextEventPublisher.getIfAvailable(
                        () -> new ContextEventPublisher(List.of())))
                .contextSectionRegistry(ContextSectionRegistry.of(sections))
                // Dereferenced per round rather than here: the registry collects tool definitions,
                // including the compaction tool whose compacter depends on this manager, so an
                // eager lookup closes a construction cycle.
                .toolRegistrySupplier(toolRegistry::getIfAvailable)
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(ContextEventPublisher.class)
    public ContextEventPublisher contextEventPublisher(List<ContextListener> contextListeners){
        return new ContextEventPublisher(contextListeners);
    }

    /**
     * The streaming surface. Separate from {@link RuntimeEventPublisher} so a renderer subscribes to
     * per-token events without also receiving every lifecycle fact, and so an auditor is not woken at
     * token frequency.
     */
    @Bean
    @ConditionalOnMissingBean(AgentEventPublisher.class)
    public AgentEventPublisher agentEventPublisher(List<AgentStreamListener> agentStreamListeners){
        return new AgentEventPublisher(agentStreamListeners);
    }


    /**
     * Applying a summary is "resolve the text, ask the manager to rebuild": the rebuild reports
     * itself, so the applier needs no second collaborator type — but it does carry the save action.
     * A rebuild publishes a fact, and that fact must have a stored session behind it; the repository
     * stays the runtime's business, only its {@code save} is handed over.
     */
    @Bean
    @ConditionalOnMissingBean(CompactSummaryApplier.class)
    public CompactSummaryApplier compactSummaryApplier(ConversationManager conversationManager,
                                                       ExecutionRepository executions){
        return new DefaultCompactSummaryApplier(conversationManager, executions::save);
    }


    @Bean
    @ConditionalOnMissingBean
    public SkillLoader skillLoader(ObjectProvider<SkillResolver> skillResolver){
        return new FileSystemSkillLoader(skillResolver.getIfAvailable());
    }

    /**
     * The default resolver reads the front matter with the framework's own parser, so it needs no
     * parsing dependency of its own and never disagrees with {@code read_skill} about a name. An
     * application that names Skills differently replaces this bean and the reader follows.
     */
    @Bean
    @ConditionalOnMissingBean(SkillResolver.class)
    SkillResolver skillResolver() {
        return new DefaultSkillResolver();
    }

    @Bean
    @ConditionalOnMissingBean
    public Tokenizer tokenizer(TokenEstimator tokenEstimator) {
        return new DefaultTokenizer(tokenEstimator);
    }

    /**
     * Tracks how much of the context window an execution has consumed.
     *
     * <p>The window is read from the execution's request on every usage report, so a window the
     * application revises mid-run is reflected from the next notification on.</p>
     *
     * <p>The tool registry is passed as an {@link ObjectProvider} and only its resolver is handed to
     * the reporter: an injection point alone does not defer resolution, and calling
     * {@code getIfAvailable()} here would build the registry during the creation of this bean. The
     * registry is assembled from the tool definitions, one of which is the context-compaction tool
     * whose compacter needs this reporter, so an eager lookup closes a construction cycle and the
     * application context cannot start. The provider is dereferenced per usage report instead, when
     * every bean already exists.</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ContextUsageReporter contextUsageReporter(
            Tokenizer tokenizer, ContextEventPublisher publisher,
            AgentLoopProperties loopProperties, ObjectProvider<ToolRegistry> toolRegistry) {
        return new ContextUsageReporter(tokenizer, publisher,
                loopProperties.getUsageReportInterval(), toolRegistry::getIfAvailable);
    }

    /**
     * The local history pruner of the fallback squeeze band.
     *
     * <p>Gated by name, not by {@code ContextCompacter.class}: both compacters implement that
     * interface and coexist in the same context, so a type-level condition would make either one
     * cancel the other depending on registration order.</p>
     */
    @Bean
    @ConditionalOnMissingBean(name = "contextPruner")
    public DefaultContextPruner contextPruner(ContextUsageReporter usage,
                                             List<ContextAttachmentProvider> attachments) {
        return new DefaultContextPruner(usage, ContextAttachmentProvider.compose(attachments));
    }

    @Bean
    @ConditionalOnMissingBean(name = "modelCompacter")
    public DefaultModelCompacter modelCompacter(RequestCompactModelResolver models, ExecutionRepository executions,
                                                ConversationManager conversations, List<ContextAttachmentProvider> attachments,
                                                ContextUsageReporter usage, CompactSummaryApplier compactSummaryApplier,
                                                List<CompactInputCustomizer> inputCustomizers,
                                                ModelGateway modelGateway) {
        return DefaultModelCompacter.builder()
                .contextAttachmentProvider(ContextAttachmentProvider.compose(attachments))
                .usage(usage)
                .conversationManager(conversations)
                .executions(executions)
                .compactionModels(models::resolve)
                .modelGateway(modelGateway)
                .summaryApplier(compactSummaryApplier)
                .inputCustomizer(CompactInputCustomizer.compose(inputCustomizers))
                .build();
    }

    /**
     * Compaction resolves its model from the request, never from an application-level default.
     *
     * <p>A request that compacts carries the configuration reference the rest of its calls use, so
     * the summary runs on a model the application explicitly selected. The call semantics of a
     * summary are the framework's own ({@link ModelBehavior#COMPACT}), not a second configuration
     * file: connection and behavior are stated by whoever asked for the run.</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public RequestCompactModelResolver requestCompactModelResolver(
            ObjectProvider<SensitiveDataProvider<ModelConfig>> configurations) {
        return new RequestCompactModelResolver(configurations.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(ContextAttachmentProvider.class)
    public ContextAttachmentProvider contextAttachmentProvider() {
        return ContextAttachmentProvider.NONE;
    }

    @Bean
    @ConditionalOnMissingBean(CompactInputCustomizer.class)
    public CompactInputCustomizer compactInputCustomizer() {
        return CompactInputCustomizer.NONE;
    }
}
