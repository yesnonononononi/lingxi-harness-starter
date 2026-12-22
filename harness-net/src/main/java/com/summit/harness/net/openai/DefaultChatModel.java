package com.summit.harness.net.openai;

import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import lombok.Builder;
import lombok.RequiredArgsConstructor;

import java.net.http.HttpClient;

/**
 * OpenAI-compatible chat model: one resolver serves both the synchronous and the streamed call.
 *
 * <p>The streamed call opens its session inside the resolver and returns, so a failure to prepare
 * the request is the only one that still surfaces here — it is handed to the callback the same way
 * a failure mid-stream is.</p>
 */
@Builder
@RequiredArgsConstructor
public class DefaultChatModel implements ChatModel {
    private final TextModelConfig modelConfig;
    private final ModelChatResolver modelChatResolver;
    private final HttpClient httpClient;

    @Override
    public ChatResponseEntity chat(ChatRequestEntity request) {
        TextModelConfig synchronous = modelConfig.toBuilder().stream(false).build();
        return modelChatResolver.resolve(httpClient, synchronous, request, null);
    }

    @Override
    public void chat(ChatRequestEntity request, StreamingChatResponseHandler handler) {
        try {
            modelChatResolver.resolve(httpClient, modelConfig.toBuilder().stream(true).build(), request, handler);
        } catch (RuntimeException | Error error) {
            handler.onError(error);
        }
    }
}
