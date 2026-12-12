package com.summit.core.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.Audio;
import com.summit.core.agent.GeneratedAttachments;
import com.summit.core.agent.Image;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.model.ModalityOptions;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.image.ImageGenerationOptions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Attachments and generation options carry every modality in one holder, and old payloads still read. */
class MediaAttachmentJsonTest {
    private final ObjectMapper mapper = ExecutionJson.newObjectMapper();

    @Test
    void attachmentsRoundTripAndKeepTheirOwnKind() throws Exception {
        AiMessageEntity original = AiMessageEntity.builder().text("done")
                .attachments(GeneratedAttachments.builder()
                        .images(List.of(Image.from("aW1hZ2U=")))
                        .audios(List.of(Audio.from("YXVkaW8=", "audio/wav")))
                        .build())
                .build();

        String json = mapper.writeValueAsString(original);
        AiMessageEntity restored = mapper.readValue(json, AiMessageEntity.class);

        assertFalse(mapper.readTree(json).has("images"), "the legacy top-level field must not be written any more");
        assertEquals("YXVkaW8=", restored.getAudios().getFirst().getBase64Data());
        assertEquals("audio/wav", restored.getAudios().getFirst().mimeType());
        assertEquals("aW1hZ2U=", restored.getImages().getFirst().getBase64Data());
        assertEquals(json, mapper.writeValueAsString(restored));
    }

    @Test
    void legacyImageFieldStillRestores() throws Exception {
        AiMessageEntity restored = mapper.readValue(
                "{\"type\":\"AI\",\"text\":\"drawn\",\"images\":[{\"base64Data\":\"aW1hZ2U=\",\"mimeType\":\"image/png\"}]}",
                AiMessageEntity.class);

        assertEquals("aW1hZ2U=", restored.getImages().getFirst().getBase64Data());
        assertTrue(restored.getAudios().isEmpty());
        assertFalse(mapper.readTree(mapper.writeValueAsString(restored)).has("images"));
    }

    @Test
    void setImagesKeepsSpeechTheMessageAlreadyCarries() {
        AiMessageEntity message = AiMessageEntity.builder()
                .attachments(GeneratedAttachments.ofAudios(List.of(Audio.from("YXVkaW8=")))).build();

        message.setImages(List.of(Image.from("aW1hZ2U=")));

        assertEquals("aW1hZ2U=", message.getImages().getFirst().getBase64Data());
        assertEquals(1, message.getAudios().size());
    }

    @Test
    void responseMetaCarriesTheSameHolder() {
        ChatResponseEntity response = ChatResponseEntity.builder()
                .meta(ChatResponseEntity.Meta.builder()
                        .attachments(GeneratedAttachments.ofAudios(List.of(Audio.from("YXVkaW8="))))
                        .build())
                .build();

        assertEquals(1, response.getMeta().getAudios().size());
        assertTrue(response.getMeta().getImages().isEmpty());
        assertTrue(ChatResponseEntity.Meta.builder().build().getImages().isEmpty());
    }

    @Test
    void generationOptionsAreKeptPerModality() throws Exception {
        ModalityOptions options = ModalityOptions.builder()
                .image(new ImageGenerationOptions("1024x1024", null, 1))
                .audio(AudioGenerationOptions.builder().voice("coral").speed(1.5).build())
                .build();

        assertEquals(options, mapper.readValue(mapper.writeValueAsString(options), ModalityOptions.class));
        assertEquals(options, ChatRequestEntity.builder().modalityOptions(options).build().getModalityOptions());
        assertEquals(ModalityOptions.EMPTY, ChatRequestEntity.builder().build().getModalityOptions());
    }
}
