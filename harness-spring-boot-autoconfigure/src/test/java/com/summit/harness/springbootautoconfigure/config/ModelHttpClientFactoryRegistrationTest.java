package com.summit.harness.springbootautoconfigure.config;

import com.summit.harness.net.anthropic.AnthropicChatModel;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.model.ModelProvider;
import com.summit.harness.net.openai.DefaultChatModel;
import com.summit.harness.net.openai.audio.DefaultAudioModel;
import com.summit.harness.net.openai.image.DefaultImageModel;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.net.http.HttpClient;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

class ModelHttpClientFactoryRegistrationTest {
    @Test
    void defaultTransportUsesJdkHttpClient() {
        try (var context = new AnnotationConfigApplicationContext(ModelProviderConfig.class)) {
            assertEquals(Duration.ofSeconds(15), context.getBean("netModelHttpClient", HttpClient.class)
                    .connectTimeout().orElseThrow());
        }
    }

    @Test
    void allBuiltInChannelsUseNetModelsWithTheNamedClientOverride() {
        try (var client = HttpClient.newHttpClient();
             var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("netModelHttpClient", HttpClient.class, () -> client);
            context.register(ModelProviderConfig.class);
            context.refresh();
            assertSame(client, context.getBean("netModelHttpClient", HttpClient.class));
            // One provider per protocol and model interface; which command drives it is the caller's choice.
            assertInstanceOf(DefaultChatModel.class,
                    context.getBean("openAiChatModelProvider", ModelProvider.class)
                            .create(TextModelConfig.builder().apiKey("test").modelName("test").maxTokens(1024).build()));
            assertInstanceOf(AnthropicChatModel.class,
                    context.getBean("anthropicChatModelProvider", ModelProvider.class)
                            .create(TextModelConfig.builder().apiKey("test").modelName("test").maxTokens(1024).build()));
            assertInstanceOf(DefaultImageModel.class,
                    context.getBean("openAiImageModelProvider", ModelProvider.class)
                            .create(VisionModelConfig.builder().apiKey("test").modelName("test").build()));
            assertInstanceOf(DefaultAudioModel.class,
                    context.getBean("openAiAudioModelProvider", ModelProvider.class)
                            .create(AudioModelConfig.builder().apiKey("test").modelName("test").build()));
        }
    }
}
