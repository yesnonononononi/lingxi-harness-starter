package com.summit.core.conversation.api;

import com.summit.core.conversation.message.Message;
import com.summit.core.model.ModalityOptions;
import com.summit.core.tool.ToolDefinition;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class ChatRequestEntity {
    private List<Message> messages;
    private List<ToolDefinition<?>> tools;
    /**
     * Per-modality generation specifications.
     *
     * <p>A new modality adds a component to {@link ModalityOptions} rather than another field here,
     * so the invoker that owns that modality reads its own component and no request consumer has to
     * learn about it.</p>
     */
    private ModalityOptions modalityOptions;

    /** Never {@code null}: a request that states no specifications carries the empty set. */
    public ModalityOptions getModalityOptions() {
        return modalityOptions == null ? ModalityOptions.EMPTY : modalityOptions;
    }

    /** Per-request dynamic HTTP headers merged on top of {@code ModelConfig.headers} at transport time. */
    private java.util.Map<String, String> headers = java.util.Map.of();

    public void setHeaders(java.util.Map<String, String> headers) {
        this.headers = com.summit.core.conf.ModelHeaders.normalize(headers);
    }

    /** Never {@code null}: a request that states no dynamic headers carries the empty map. */
    public java.util.Map<String, String> headersOrEmpty() {
        return com.summit.core.conf.ModelHeaders.normalize(headers);
    }

    public static class ChatRequestEntityBuilder {
        private java.util.Map<String, String> headers = java.util.Map.of();

        public ChatRequestEntityBuilder headers(java.util.Map<String, String> headers) {
            this.headers = com.summit.core.conf.ModelHeaders.normalize(headers);
            return this;
        }
    }
}
