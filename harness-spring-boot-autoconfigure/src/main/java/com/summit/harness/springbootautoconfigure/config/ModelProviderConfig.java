package com.summit.harness.springbootautoconfigure.config;

import com.summit.harness.net.anthropic.AnthropicChatModelProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.model.ModelConfigProcessor;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.image.ImageModel;
import com.summit.runtime.model.DefaultModelGateway;
import com.summit.runtime.model.bindings.StandardInvokerBindings;
import com.summit.harness.net.openai.MessageSerializer;
import com.summit.harness.net.openai.ModelChatResolver;
import com.summit.harness.net.openai.OpenAiChatModelProvider;
import com.summit.harness.net.openai.RequestBodyFactory;
import com.summit.harness.net.openai.ResponseSerializer;
import com.summit.harness.net.openai.audio.OpenAiAudioModelProvider;
import com.summit.harness.net.openai.image.OpenAiImageModelProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import com.summit.harness.net.transport.ProtocolEndpointProcessor;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Registers the built-in protocol implementations and the gateway that routes to them.
 *
 * <p>A provider states two facts a request also states — the protocol it speaks and the model
 * interface it builds — so two providers for the same interface under different protocols coexist
 * without naming any capability. What a configuration can <em>do</em> is decided by the command its
 * caller passes, and that decision happens in the gateway, not here.</p>
 *
 * <p>Gating stays by bean <em>name</em>: the providers are collected into a list, so a type-level
 * condition would let an application provider replace every built-in of that interface at once.</p>
 */
@AutoConfiguration
public class ModelProviderConfig {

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

    @Bean(name = "openAiChatModelProvider")
    @ConditionalOnMissingBean(name = "openAiChatModelProvider")
    public ModelProvider<TextModelConfig, ChatModel> openAiChatModelProvider(
            @Qualifier("netModelHttpClient") HttpClient client, ModelChatResolver resolver) {
        return new OpenAiChatModelProvider(resolver, client);
    }

    @Bean(name = "anthropicChatModelProvider")
    @ConditionalOnMissingBean(name = "anthropicChatModelProvider")
    public ModelProvider<TextModelConfig, ChatModel> anthropicChatModelProvider(
            @Qualifier("netModelHttpClient") HttpClient client) {
        return new AnthropicChatModelProvider(client, new ObjectMapper());
    }

    @Bean(name = "openAiImageModelProvider")
    @ConditionalOnMissingBean(name = "openAiImageModelProvider")
    public ModelProvider<VisionModelConfig, ImageModel> openAiImageModelProvider(
            @Qualifier("netModelHttpClient") HttpClient client) {
        return new OpenAiImageModelProvider(client, new ObjectMapper());
    }

    @Bean(name = "openAiAudioModelProvider")
    @ConditionalOnMissingBean(name = "openAiAudioModelProvider")
    public ModelProvider<AudioModelConfig, AudioModel> openAiAudioModelProvider(
            @Qualifier("netModelHttpClient") HttpClient client) {
        return new OpenAiAudioModelProvider(client, new ObjectMapper());
    }

    /**
     * The one routing entry point, assembled from every provider the context holds.
     *
     * <p>An application adds a protocol by registering a provider and a command by registering a
     * binding; neither requires touching this class. The built-in bindings are always merged in, so an
     * application that adds one does not restate the five it inherited.</p>
     *
     * <p>The configuration pipeline starts with {@link ProtocolEndpointProcessor}, which completes a
     * base URL into the operation endpoint when the configuration asks for it. Application processors
     * run after it, in their own order, and see a configuration that is already complete.</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ModelGateway modelGateway(List<ModelProvider<?, ?>> providers,
                                     ObjectProvider<ModelInvokerBinding<?, ?, ?, ?>> bindings,
                                     ObjectProvider<ModelConfigProcessor> processors) {
        List<ModelInvokerBinding<?, ?, ?, ?>> allBindings = new ArrayList<>(StandardInvokerBindings.all());
        bindings.orderedStream().forEach(allBindings::add);
        List<ModelConfigProcessor> pipeline = new ArrayList<>();
        pipeline.add(new ProtocolEndpointProcessor());
        processors.orderedStream().forEach(pipeline::add);
        return new DefaultModelGateway(providers, allBindings, pipeline);
    }
}
