package com.summit.runtime.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Two stated facts — protocol and the streaming flag — decide the invoker; nothing is remembered. */
class RequestModelSelectionTest {

    private final List<ModelConfig> built = new ArrayList<>();
    private final ModelProviderRegistry<ChatModel> chatProviders = new ModelProviderRegistry<>(List.of(provider(ModelProtocol.OPENAI,
            config -> { built.add(config); return request -> null; })));
    private final ModelProviderRegistry<StreamingChatModel> streamingProviders = new ModelProviderRegistry<>(List.of(
            new ModelProvider<>() {
                public ModelProtocol protocol() { return ModelProtocol.OPENAI; }
                public StreamingChatModel create(ModelConfig config) {
                    built.add(config);
                    return (request, handler) -> { };
                }
            }));
    private final DefaultRequestModelInvokerFactory factory = new DefaultRequestModelInvokerFactory(chatProviders, streamingProviders);

    @Test
    void protocolPicksTheImplementationAndTheStreamingFlagPicksTheInvoker() {
        ModelConfig base = ModelConfig.builder().protocol(ModelProtocol.OPENAI).modelName("m").build();

        var sync = factory.select(base);
        assertFalse(sync.streaming());
        assertInstanceOf(DefaultChatModelInvoker.class, sync.invoker());

        var stream = factory.select(base.toBuilder().stream(true).build());
        assertTrue(stream.streaming());
        assertInstanceOf(DefaultStreamingModelInvoker.class, stream.invoker());

        assertEquals(List.of("m", "m"), built.stream().map(ModelConfig::getModelName).toList());
    }

    @Test
    void aConfigurationWithoutAProtocolIsRejectedInsteadOfGuessed() {
        assertThrows(NullPointerException.class, () -> factory.select(ModelConfig.builder().modelName("claude-3").build()));
    }

    @Test
    void anUnregisteredProtocolNamesTheProtocolItLacks() {
        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class,
                () -> factory.select(ModelConfig.builder().protocol(ModelProtocol.ANTHROPIC).build()));
        assertTrue(error.getMessage().contains("ANTHROPIC"));
    }

    @Test
    void everySelectionReadsTheConfigurationItWasGiven() {
        ModelConfig first = ModelConfig.builder().protocol(ModelProtocol.OPENAI).modelName("first").maxRetries(0).build();
        ModelConfig second = first.toBuilder().maxRetries(3).build();

        factory.select(first);
        factory.select(second);

        // 没有缓存共享同一个模型实例：改过的配置在下一个请求就生效，不会被早先的条目遮住
        assertEquals(0, built.get(0).getMaxRetries());
        assertEquals(3, built.get(1).getMaxRetries());
    }

    private static ModelProvider<ChatModel> provider(ModelProtocol protocol, java.util.function.Function<ModelConfig, ChatModel> factory) {
        return new ModelProvider<>() {
            public ModelProtocol protocol() { return protocol; }
            public ChatModel create(ModelConfig config) { return factory.apply(config); }
        };
    }
}
