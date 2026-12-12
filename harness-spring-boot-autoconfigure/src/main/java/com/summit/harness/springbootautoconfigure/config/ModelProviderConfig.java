package com.summit.harness.springbootautoconfigure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import anthropic.AnthropicChatModel;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.conf.ModelConfig;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.image.ImageModel;
import com.summit.core.model.streaming.StreamingChatModel;
import com.summit.harness.springbootautoconfigure.properties.CompactContextModelProperties;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentChatProperties;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentImageProperties;
import openAi.DefaultChatModel;
import openAi.MessageSerializer;
import openAi.ModelChatResolver;
import openAi.RequestBodyFactory;
import openAi.ResponseSerializer;
import openAi.audio.DefaultAudioModel;
import openAi.image.DefaultImageModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;

/**
 * Registers the built-in protocol implementations for each capability.
 *
 * <p>One provider per protocol per capability, keyed by protocol rather than by name: two names for
 * the same implementation (a {@code -streaming} twin, a {@code -compact} twin) only ever differed in
 * the configuration a caller passed in, which the caller can pass under any name it likes.</p>
 *
 * <p>Gating stays by bean <em>name</em>: the providers of one capability are collected into a list,
 * so a type-level condition would let an application provider replace both built-ins at once.</p>
 */
@AutoConfiguration
@EnableConfigurationProperties({AgentChatProperties.class, AgentImageProperties.class, CompactContextModelProperties.class})
public class ModelProviderConfig {

    @Bean
    @ConditionalOnMissingBean(name = "chatModelModelProvider")
    public ModelProvider<ChatModel> chatModelModelProvider(@Qualifier("netModelHttpClient") HttpClient client,
                                                          ModelChatResolver resolver) {
        return provider(ModelProtocol.OPENAI, config -> new DefaultChatModel(config, resolver, client));
    }

    @Bean
    @ConditionalOnMissingBean(name = "streamingChatModelModelProvider")
    public ModelProvider<StreamingChatModel> streamingChatModelModelProvider(@Qualifier("netModelHttpClient") HttpClient client,
                                                                           ModelChatResolver resolver) {
        return provider(ModelProtocol.OPENAI, config -> new DefaultChatModel(config, resolver, client));
    }

    @Bean(name = "netModelHttpClient", destroyMethod = "close")
    @ConditionalOnMissingBean(name = "netModelHttpClient")
    public HttpClient netModelHttpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Bean
    @ConditionalOnMissingBean
    public ModelChatResolver netModelChatResolver() {
        ObjectMapper mapper = new ObjectMapper();
        return new ModelChatResolver(new RequestBodyFactory(new MessageSerializer(mapper), mapper),
                mapper, new ResponseSerializer());
    }

    @Bean
    @ConditionalOnMissingBean(name = "streamingModelProviderRegistry")
    public ModelProviderRegistry<StreamingChatModel> streamingModelProviderRegistry(List<ModelProvider<StreamingChatModel>> providers) {
        return new ModelProviderRegistry<>(providers);
    }

    @Bean
    @ConditionalOnMissingBean(name = "anthropicChatModelProvider")
    public ModelProvider<ChatModel> anthropicChatModelProvider(@Qualifier("netModelHttpClient") HttpClient client) {
        ObjectMapper mapper = new ObjectMapper();
        return provider(ModelProtocol.ANTHROPIC, config -> new AnthropicChatModel(config, client, mapper));
    }

    @Bean
    @ConditionalOnMissingBean(name = "anthropicStreamingModelProvider")
    public ModelProvider<StreamingChatModel> anthropicStreamingModelProvider(@Qualifier("netModelHttpClient") HttpClient client) {
        ObjectMapper mapper = new ObjectMapper();
        return provider(ModelProtocol.ANTHROPIC, config -> new AnthropicChatModel(config, client, mapper));
    }

    @Bean
    @ConditionalOnMissingBean(name = "imageModelConfig")
    public ModelConfig imageModelConfig(AgentImageProperties properties) {
        return ModelConfig.builder()
                .protocol(properties.getProtocol())
                .baseUrl(properties.getBaseUrl())
                .apiKey(properties.getApiKey())
                .modelName(properties.getModelName())
                .timeout(properties.getTimeout())
                .maxRetries(properties.getMaxRetries())
                .imageOptions(new ModelConfig.ImageOptions(properties.getQuality(), properties.getSize(),
                        properties.getCustomHeaders(), properties.getCount()))
                .build();
    }

    @Bean(name = "commonImageModelProvider")
    @ConditionalOnMissingBean(name = "commonImageModelProvider")
    public ModelProvider<ImageModel> commonImageModelProvider(@Qualifier("netModelHttpClient") HttpClient client) {
        ObjectMapper mapper = new ObjectMapper();
        return provider(ModelProtocol.OPENAI, config -> new DefaultImageModel(client, mapper, config.toBuilder().build()));
    }

    @Bean
    @ConditionalOnMissingBean(name = "imageModelProviderRegistry")
    public ModelProviderRegistry<ImageModel> imageModelProviderRegistry(List<ModelProvider<ImageModel>> providers) {
        return new ModelProviderRegistry<>(providers);
    }

    @Bean(name = "commonAudioModelProvider")
    @ConditionalOnMissingBean(name = "commonAudioModelProvider")
    public ModelProvider<AudioModel> commonAudioModelProvider(@Qualifier("netModelHttpClient") HttpClient client) {
        ObjectMapper mapper = new ObjectMapper();
        return provider(ModelProtocol.OPENAI, config -> new DefaultAudioModel(client, mapper, config.toBuilder().build()));
    }

    @Bean(name = "audioModelProviderRegistry")
    @ConditionalOnMissingBean(name = "audioModelProviderRegistry")
    public ModelProviderRegistry<AudioModel> audioModelProviderRegistry(List<ModelProvider<AudioModel>> providers) {
        return new ModelProviderRegistry<>(providers);
    }

    @Bean
    @ConditionalOnMissingBean(name = "chatModelProviderRegistry")
    public ModelProviderRegistry<ChatModel> chatModelProviderRegistry(List<ModelProvider<ChatModel>> providers) {
        return new ModelProviderRegistry<>(providers);
    }

    private static <T> ModelProvider<T> provider(ModelProtocol protocol, Function<ModelConfig, T> factory) {
        return new ModelProvider<>() {
            @Override
            public ModelProtocol protocol() {
                return protocol;
            }

            @Override
            public T create(ModelConfig config) {
                return factory.apply(config);
            }
        };
    }
}
