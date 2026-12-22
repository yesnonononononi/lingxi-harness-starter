package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.compact.TokenEstimator;
import com.summit.harness.net.openai.OpenAiTokenizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Neutral model plumbing: token estimation.
 *
 * <p>No model configuration is supplied here. A connection, a protocol and an output budget are
 * stated by the request that needs them, so the framework owns no application-level model at all:
 * a request without a configuration reference fails instead of silently borrowing one from a
 * properties file. Routing lives with the providers, in {@link ModelProviderConfig}.</p>
 */
@AutoConfiguration
public class ModelConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TokenEstimator tokenEstimator() {
        return new OpenAiTokenizer();
    }
}
