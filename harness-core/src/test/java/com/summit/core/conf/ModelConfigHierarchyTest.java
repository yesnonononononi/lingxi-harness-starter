package com.summit.core.conf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.json.ExecutionJson;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.TranscriptionOptions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The capability split of the model configuration: each subclass keeps its own options across JSON,
 * and one capability is demanded of a selection through a single entry point.
 */
class ModelConfigHierarchyTest {

    private final ObjectMapper mapper = ExecutionJson.newObjectMapper();

    @Test
    void textSelectionKeepsItsOwnOptionsAcrossJson() throws Exception {
        TextModelConfig config = TextModelConfig.builder()
                .protocol(ModelProtocol.ANTHROPIC).maxRetries(0).maxTokens(4096).stream(true)
                .reasoningEffort("high").returnThinking(true).sendThinking(true)
                .anthropicOptions(new AnthropicOptions("enabled", 2048, true, "1h", true))
                .build();

        String json = mapper.writeValueAsString(config);
        assertEquals(config, mapper.readValue(json, TextModelConfig.class));
        var tree = mapper.readTree(json);
        assertEquals("enabled", tree.path("anthropicOptions").path("thinkingType").asText());
        assertFalse(tree.has("imageOptions"), "a text selection carries no image options");
        assertFalse(tree.has("tts"));
        assertFalse(tree.has("stt"));
    }

    @Test
    void visionAndAudioSelectionsCarryOnlyTheirOwnOptions() throws Exception {
        VisionModelConfig vision = VisionModelConfig.builder()
                .imageOptions(new ImageOptions("high", "1024x1024", Map.of("X-Route", "images")))
                .build();
        assertEquals(vision, mapper.readValue(mapper.writeValueAsString(vision), VisionModelConfig.class));
        assertEquals("images", mapper.readTree(mapper.writeValueAsString(vision))
                .path("imageOptions").path("customHeaders").path("X-Route").asText());

        AudioModelConfig audio = AudioModelConfig.builder()
                .tts(AudioGenerationOptions.builder().voice("alloy").build())
                .stt(TranscriptionOptions.builder().language("zh").build())
                .build();
        assertEquals(audio, mapper.readValue(mapper.writeValueAsString(audio), AudioModelConfig.class));
        assertFalse(mapper.readTree(mapper.writeValueAsString(audio)).has("maxTokens"));
    }

    @Test
    void oneCapabilityIsDemandedThroughOneEntryPoint() {
        assertEquals("chat", TextModelConfig.builder().modelName("chat").build().asText().getModelName());
        assertEquals("audio", AudioModelConfig.builder().modelName("audio").build().asAudio().getModelName());

        IllegalArgumentException wrong = assertThrows(IllegalArgumentException.class,
                () -> VisionModelConfig.builder().build().asText());
        assertTrue(wrong.getMessage().contains("text"), wrong.getMessage());
        assertTrue(wrong.getMessage().contains("VisionModelConfig"), wrong.getMessage());
    }

    /**
     * Three states, one meaning each: a configuration that never mentioned vision, one that allowed
     * it, and one that ruled it out. The unstated case reads as supported, and a stored entry written
     * before the field existed must land in it rather than silently losing the model's ability.
     */
    @Test
    void theVisionFlagReadsItsThreeStatesTheSameWayEverywhere() throws Exception {
        assertTrue(TextModelConfig.builder().build().visionSupported(), "unstated must not mean blind");
        assertEquals(true, mapper.readValue("{}", TextModelConfig.class).visionSupported());
        assertTrue(TextModelConfig.builder().supportsVision(true).build().visionSupported());
        assertFalse(TextModelConfig.builder().supportsVision(false).build().visionSupported());

        assertTrue(ModelConfig.visionSupported(null), "the rule the runtime reads too");
        assertFalse(ModelConfig.visionSupported(Boolean.FALSE));
    }

    @Test
    void absentFieldsKeepTheDefaultsConsumersRelyOn() throws Exception {
        for (ModelConfig config : new ModelConfig[]{TextModelConfig.builder().build(),
                mapper.readValue("{}", TextModelConfig.class)}) {
            assertEquals(3, config.getMaxRetries());
        }
        assertNull(TextModelConfig.builder().build().getAnthropicOptions());
        assertNull(VisionModelConfig.builder().build().getImageOptions());
        assertNull(AudioModelConfig.builder().build().getTts());
    }

    @Test
    void imageHeadersAreAnImmutableSnapshot() {
        Map<String, String> headers = new HashMap<>(Map.of("X-Route", "images"));
        var options = new ImageOptions(null, null, headers);
        headers.put("X-Route", "changed");
        assertEquals("images", options.customHeaders().get("X-Route"));
        assertThrows(UnsupportedOperationException.class, () -> options.customHeaders().put("X-Route", "changed"));
        assertTrue(ImageOptions.builder().build().customHeaders().isEmpty());
    }
}
