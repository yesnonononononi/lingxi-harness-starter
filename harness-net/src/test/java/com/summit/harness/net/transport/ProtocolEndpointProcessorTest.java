package com.summit.harness.net.transport;

import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.model.ModelConfigProcessor;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.command.ImageCommand;
import com.summit.core.model.command.ImageEditCommand;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.command.SpeechCommand;
import com.summit.core.model.command.TranscriptionCommand;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The endpoint pipeline: one base URL plus the protocol's path table, and nothing otherwise.
 *
 * <p>Every case here is about an explicit decision. A configuration that did not ask for completion
 * keeps the URL it stated, a base URL is completed per operation, and a URL that is not a base is
 * refused with the endpoint it would have produced rather than joined into a path nobody configured.</p>
 */
class ProtocolEndpointProcessorTest {

    private static final String BASE = "https://api.example/v1";

    private final ModelConfigProcessor processor = new ProtocolEndpointProcessor();

    @Test
    void anUnstatedSwitchLeavesTheConfiguredEndpointVerbatim() {
        TextModelConfig configured = text(ModelProtocol.OPENAI, "https://relay.example/proxy/chat", false);
        assertSame(configured, processor.process(configured, ModelChatCommand.class));

        TextModelConfig declined = text(ModelProtocol.OPENAI, "https://relay.example/proxy/chat", true)
                .toBuilder().appendEndpoint(false).build();
        assertSame(declined, processor.process(declined, ModelChatCommand.class));
    }

    @Test
    void anOpenAiBaseUrlIsCompletedPerOperation() {
        assertEquals(BASE + "/chat/completions",
                processor.process(text(ModelProtocol.OPENAI, BASE, true), ModelChatCommand.class).getBaseUrl());
        assertEquals(BASE + "/images/generations",
                processor.process(image(ModelProtocol.OPENAI), ImageCommand.class).getBaseUrl());
        assertEquals(BASE + "/images/edits",
                processor.process(image(ModelProtocol.OPENAI), ImageEditCommand.class).getBaseUrl());
        assertEquals(BASE + "/audio/speech",
                processor.process(audio(ModelProtocol.OPENAI), SpeechCommand.class).getBaseUrl());
        assertEquals(BASE + "/audio/transcriptions",
                processor.process(audio(ModelProtocol.OPENAI), TranscriptionCommand.class).getBaseUrl());
    }

    @Test
    void anAnthropicBaseUrlIsCompletedOnlyForTheOperationItServes() {
        assertEquals(BASE + "/messages",
                processor.process(text(ModelProtocol.ANTHROPIC, BASE, true), ModelChatCommand.class).getBaseUrl());

        // No provider serves an image over Anthropic, so no path is invented for it here.
        VisionModelConfig configured = image(ModelProtocol.ANTHROPIC);
        assertSame(configured, processor.process(configured, ImageCommand.class));
    }

    @Test
    void theCompletedConfigurationKeepsItsFamily() {
        ModelConfig completed = processor.process(image(ModelProtocol.OPENAI), ImageEditCommand.class);
        assertInstanceOf(VisionModelConfig.class, completed);
        assertEquals("test-image", ((VisionModelConfig) completed).getModelName());
        assertTrue(completed.getAppendEndpoint());

        assertInstanceOf(AudioModelConfig.class, processor.process(audio(ModelProtocol.OPENAI), SpeechCommand.class));
        assertInstanceOf(TextModelConfig.class,
                processor.process(text(ModelProtocol.OPENAI, BASE, true), ModelChatCommand.class));
    }

    @Test
    void trailingSlashesAreNotPartOfTheBase() {
        assertEquals(BASE + "/chat/completions",
                processor.process(text(ModelProtocol.OPENAI, BASE + "//", true), ModelChatCommand.class).getBaseUrl());
    }

    @Test
    void aUrlThatIsNotABaseFailsWithTheEndpointItWouldHaveProduced() {
        TextModelConfig configured = text(ModelProtocol.OPENAI, "https://relay.example/proxy/chat", true);

        NonRetriableModelException error = assertThrows(NonRetriableModelException.class,
                () -> processor.process(configured, ModelChatCommand.class));

        assertTrue(error.getMessage().contains("https://relay.example/proxy/chat"));
        assertTrue(error.getMessage().contains("/v1"));
        assertTrue(error.getMessage().contains("https://relay.example/proxy/chat/chat/completions"));
    }

    @Test
    void aConfigurationWithoutABaseUrlIsLeftToTheProviderThatSendsIt() {
        TextModelConfig unset = TextModelConfig.builder().protocol(ModelProtocol.OPENAI).appendEndpoint(true).build();
        assertSame(unset, processor.process(unset, ModelChatCommand.class));

        TextModelConfig blank = unset.toBuilder().baseUrl("  ").build();
        assertSame(blank, processor.process(blank, ModelChatCommand.class));
    }

    private static VisionModelConfig image(ModelProtocol protocol) {
        return VisionModelConfig.builder().protocol(protocol).modelName("test-image")
                .baseUrl(BASE).appendEndpoint(true).build();
    }

    private static AudioModelConfig audio(ModelProtocol protocol) {
        return AudioModelConfig.builder().protocol(protocol).modelName("test-audio")
                .baseUrl(BASE).appendEndpoint(true).build();
    }

    private static TextModelConfig text(ModelProtocol protocol, String baseUrl, boolean appendEndpoint) {
        return TextModelConfig.builder().protocol(protocol).modelName("test-text")
                .baseUrl(baseUrl).appendEndpoint(appendEndpoint).build();
    }
}
