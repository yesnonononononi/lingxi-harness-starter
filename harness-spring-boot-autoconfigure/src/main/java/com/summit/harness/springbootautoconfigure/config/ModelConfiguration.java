package com.summit.harness.springbootautoconfigure.config;

import openAi.OpenAiTokenizer;
import com.summit.core.compact.TokenEstimator;
import com.summit.core.conf.ModelConfig;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.ModelProviderRouting;
import com.summit.core.model.RequestModelInvokerFactory;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatModel;
import com.summit.harness.springbootautoconfigure.properties.CompactContextModelProperties;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentChatProperties;
import com.summit.runtime.compact.RequestCompactModelResolver;
import com.summit.runtime.model.DefaultRequestModelInvokerFactory;
import com.summit.runtime.model.ModelChannel;
import com.summit.runtime.model.ModelChannels;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Three independently configured models: chat (reasoning, thinking), stream (streaming, thinking), compact (context compaction, no thinking). */
@Slf4j
@AutoConfiguration
@EnableConfigurationProperties({AgentChatProperties.class, CompactContextModelProperties.class})
public class ModelConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "chatModelConfig")
    public ModelConfig chatModelConfig(AgentChatProperties agentChatProperties) {
        return ModelConfig.builder()
                .baseUrl(agentChatProperties.getBaseUrl())
                .apiKey(agentChatProperties.getApiKey())
                .modelName(agentChatProperties.getModelName())
                .timeout(agentChatProperties.getTimeout())
                .sendThinking(agentChatProperties.isSendThinking())
                .maxTokens(agentChatProperties.getMaxTokens())
                .reasoningEffort(agentChatProperties.getReasoningEffort())
                .returnThinking(agentChatProperties.isReturnThinking())
                .anthropicOptions(new ModelConfig.AnthropicOptions(
                        agentChatProperties.getThinkingType(), agentChatProperties.getThinkingBudgetTokens(),
                        agentChatProperties.isPromptCache(), agentChatProperties.getPromptCacheTtl(), agentChatProperties.isPromptCacheConversation()))
                .provider(ModelProviderRouting.chatProvider(agentChatProperties.getProvider(),
                        agentChatProperties.getModelName(), false))
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(name = "compactContextModelConfig")
    public ModelConfig compactContextModelConfig(CompactContextModelProperties compact,
                                                 AgentChatProperties chat) {
        // Connection may fall back to the chat model, call semantics never do: the compact profile owns
        // the output budget and the no-thinking flags, otherwise summaries inherit chat reasoning effort
        // and spend their budget thinking instead of summarizing.
        boolean dedicated = compact.isModelConfigured();
        if (!dedicated) {
            log.info("No dedicated compact model configured; reusing the chat connection with compact behavior");
        }
        return ModelConfig.builder()
                .baseUrl(dedicated ? compact.getBaseUrl() : chat.getBaseUrl())
                .apiKey(dedicated ? compact.getApiKey() : chat.getApiKey())
                .modelName(dedicated ? compact.getModelName() : chat.getModelName())
                .timeout(dedicated ? compact.getTimeout() : chat.getTimeout())
                .sendThinking(compact.isSendThinking())
                .maxTokens(compact.getMaxTokens())
                .reasoningEffort(compact.getReasoningEffort())
                .returnThinking(compact.isReturnThinking())
                .anthropicOptions(new ModelConfig.AnthropicOptions(
                        compact.getThinkingType(), compact.getThinkingBudgetTokens(),
                        compact.isPromptCache(), compact.getPromptCacheTtl(), compact.isPromptCacheConversation()))
                .provider(ModelProviderRouting.compactProvider(
                        dedicated ? compact.getProvider() : chat.getProvider(),
                        dedicated ? compact.getModelName() : chat.getModelName()))
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    public TokenEstimator tokenEstimator() {
        return new OpenAiTokenizer();
    }

    @Bean
    @ConditionalOnMissingBean(name = "defaultContextCompactModel")
    public ChatModel defaultContextCompactModel(
            ModelProviderRegistry<ChatModel> chatModelProviderRegistry,
            @Qualifier("compactContextModelConfig") ModelConfig compactContextModelConfig) {
        return RequestCompactModelResolver.createCompactModel(chatModelProviderRegistry, compactContextModelConfig);
    }

    /**
     * Media channels and their connection configurations, collected from the context.
     *
     * <p>Every media provider contributes one channel bean and one configuration bean; this method
     * only indexes them by provider. A new modality therefore adds beans, not a branch here.</p>
     */
    @Bean
    @ConditionalOnMissingBean(ModelChannels.class)
    public ModelChannels modelChannels(List<ModelChannel<?>> media, List<ModelConfig> configs) {
        Map<String, ModelConfig> modalityConfigs = new LinkedHashMap<>();
        for (ModelConfig config : configs) {
            if (config.getChannel() == null || config.getProvider() == null || config.getProvider().isBlank()) continue;
            modalityConfigs.putIfAbsent(config.getProvider().trim(), config);
        }
        return new ModelChannels(media, modalityConfigs);
    }

    @Bean
    @ConditionalOnMissingBean(RequestModelInvokerFactory.class)
    public RequestModelInvokerFactory requestModelInvokerFactory(
            AgentChatProperties properties,
            @Qualifier("chatModelConfig") ModelConfig modelConfig,
            ModelProviderRegistry<ChatModel> chatProviders,
            ModelProviderRegistry<StreamingChatModel> streamingProviders,
            ModelChannels modelChannels) {
        return new DefaultRequestModelInvokerFactory(properties.getProvider(), modelConfig,
                chatProviders, streamingProviders, modelChannels);
    }
}
