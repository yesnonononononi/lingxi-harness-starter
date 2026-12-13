package com.summit.harness.springbootautoconfigure.config;

import openAi.OpenAiTokenizer;
import com.summit.core.compact.TokenEstimator;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.RequestModelInvokerFactory;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatModel;
import com.summit.runtime.model.DefaultRequestModelInvokerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Neutral model plumbing: token estimation and the request-time invoker selection.
 *
 * <p>No model configuration is supplied here. A connection, a protocol and an output budget are
 * stated by the request that needs them, so the framework owns no application-level model at all:
 * a request without a configuration reference fails instead of silently borrowing one from a
 * properties file.</p>
 */
@AutoConfiguration
public class ModelConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TokenEstimator tokenEstimator() {
        return new OpenAiTokenizer();
    }

    @Bean
    @ConditionalOnMissingBean(RequestModelInvokerFactory.class)
    public RequestModelInvokerFactory requestModelInvokerFactory(
            ModelProviderRegistry<ChatModel> chatProviders,
            ModelProviderRegistry<StreamingChatModel> streamingProviders) {
        return new DefaultRequestModelInvokerFactory(chatProviders, streamingProviders);
    }
}
