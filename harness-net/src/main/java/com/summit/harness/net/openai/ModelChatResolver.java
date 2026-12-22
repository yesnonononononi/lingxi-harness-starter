package com.summit.harness.net.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import com.summit.core.model.streaming.StreamingHandler;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import com.summit.harness.net.sse.SseEventReader;
import com.summit.harness.net.sse.SseFrame;
import com.summit.harness.net.transport.ModelEndpoints;
import com.summit.harness.net.transport.ModelHttpRequests;
import com.summit.harness.net.transport.ProviderErrors;
import com.summit.harness.net.transport.RequestTarget;
import com.summit.harness.net.transport.StreamingSession;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Sends one OpenAI-compatible chat request and turns the response into a framework entity.
 *
 * <p>A synchronous call reads the whole body; a streamed one opens a {@link StreamingSession} and
 * returns as soon as the stream is open, so the caller can cancel it while it is still being read.</p>
 */
@RequiredArgsConstructor
public class ModelChatResolver {

    /** What a failure names; the model and endpoint follow it. */
    private static final String PREFIX = "Model request";

    /** Timeout of a call whose configuration states none: a chat request never waits forever. */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(3);

    /** A streamed request asks for Server-Sent Events; a synchronous one has nothing to ask for. */
    private static final Map<String, String> STREAM_HEADERS = Map.of("Accept", "text/event-stream");

    private final RequestBodyFactory requestBodyFactory;
    private final ObjectMapper JSON;
    private final ResponseSerializer responseSerializer;


    @RequiredArgsConstructor
    @Data
    public static class StreamingBuffer {
        private String id;
        private String name;

        @Getter(AccessLevel.PRIVATE)
        private final StringBuilder arguments = new StringBuilder();

        void appendArguments(String fragment) {
            if (fragment != null) arguments.append(fragment);
        }

        ChatCompletionResponse.Choice.Message.ToolCall finish() {
            if (id == null || id.isBlank() || name == null || name.isBlank()) {
                throw new IllegalStateException("Incomplete streamed tool call");
            }

            var function = new ChatCompletionResponse.Choice.Message.ToolCall.Function();
            function.setName(name);
            function.setArguments(arguments.toString());

            var call = new ChatCompletionResponse.Choice.Message.ToolCall();
            call.setId(id);
            call.setFunction(function);
            return call;
        }
    }

    /**
     * Sends the request. A streamed configuration delivers its response to the handler and returns
     * {@code null}; a synchronous one returns the response directly.
     *
     * @param httpClient                       client the request is sent with
     * @param modelConfig                      connection and generation settings of this call
     * @param chatRequestEntity                conversation snapshot to send
     * @param streamingModelResponseHandler    callbacks of a streamed call; unused when synchronous
     * @return the response of a synchronous call, {@code null} for a streamed one
     */
    public ChatResponseEntity resolve(HttpClient httpClient,
                                      TextModelConfig modelConfig,
                                      ChatRequestEntity chatRequestEntity,
                                      StreamingChatResponseHandler streamingModelResponseHandler) {

        boolean stream = modelConfig.isStream();

        HttpRequest httpRequest = ModelHttpRequests.post(modelConfig, ModelEndpoints.resolve(modelConfig, "Chat"),
                        stream ? STREAM_HEADERS : Map.of(),
                        chatRequestEntity == null ? Map.of() : chatRequestEntity.headersOrEmpty(),
                        DEFAULT_TIMEOUT)
                .setHeader("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        this.requestBodyFactory.build(chatRequestEntity, modelConfig), StandardCharsets.UTF_8))
                .build();
        try {

            if (stream) {
                this.streaming(httpClient, httpRequest, streamingModelResponseHandler, modelConfig);
                return null;
            }

            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());

            String body = response.body();

            int statusCode = response.statusCode();

            if (statusCode == 200) {
                var responseEntity = responseSerializer.serialize(JSON.readValue(body, ChatCompletionResponse.class));
                if (!modelConfig.isReturnThinking()) responseEntity.getAiMessageEntity().setThinking(null);
                return responseEntity;
            }

            throw ProviderErrors.failure(PREFIX, statusCode, body, JSON, targetOf(modelConfig, httpRequest));

        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new NonRetriableModelException("Model request interrupted", error);
        } catch (IOException je) {
            throw new RetriableModelException(je.getMessage(), je);
        }
    }

    /**
     * Opens the stream and returns; the session reports the assembled response or the failure.
     */
    private void streaming(HttpClient httpClient,
                           HttpRequest httpRequest,
                           StreamingChatResponseHandler streamingModelResponseHandler,
                           TextModelConfig modelConfig
    ) {
        String target = targetOf(modelConfig, httpRequest);
        new StreamingSession(httpClient, streamingModelResponseHandler, JSON, PREFIX, target,
                (body, handle) -> readStream(body, handle, modelConfig, streamingModelResponseHandler, target))
                .start(httpRequest);
    }

    /** Reads the chat-completions event stream into one response. */
    private ChatResponseEntity readStream(InputStream streamBody,
                                          StreamingHandler handle,
                                          TextModelConfig modelConfig,
                                          StreamingChatResponseHandler streamingModelResponseHandler,
                                          String target) throws IOException {

        TreeMap<Integer, StreamingBuffer> toolCallBuffer = new TreeMap<>();

        ChatCompletionResponse completionResponse = new ChatCompletionResponse();

        StringBuilder text = new StringBuilder();

        StringBuilder thinking = new StringBuilder();

        String finishReason = null;

        boolean done = false, receivedChoice = false;

        try (SseEventReader reader = new SseEventReader(
                new InputStreamReader(streamBody, StandardCharsets.UTF_8))) {

            while (true) {
                ChatCompletionResponse.Choice choice;

                checkInterruption(handle);

                Optional<SseFrame> next = reader.next();
                if (next.isEmpty()) break;

                String payload = next.get().data().strip();
                if (payload.isEmpty()) {
                    streamingModelResponseHandler.onStreamingActivity();
                    continue;
                }
                if ("[DONE]".equals(payload)) {
                    done = true;
                    break;
                }
                streamingModelResponseHandler.onStreamingActivity();

                ChatCompletionResponse response = JSON.readValue(payload, ChatCompletionResponse.class);
                if (response.getError() != null && !response.getError().isNull()) {
                    throw ProviderErrors.streamFailure(PREFIX, response.getError(), target);
                }

                ChatCompletionResponse.Usage usage = response.getUsage();
                if (usage != null) {
                    completionResponse.setUsage(usage);
                }
                if (completionResponse.getId() == null) completionResponse.setId(response.getId());
                if (completionResponse.getModel() == null) completionResponse.setModel(response.getModel());
                List<ChatCompletionResponse.Choice> choices = response.getChoices();

                if (choices == null || choices.isEmpty()) continue;
                choice = choices.getFirst();
                receivedChoice = true;

                if (choice.getFinishReason() != null) {
                    finishReason = choice.getFinishReason();
                }

                ChatCompletionResponse.Choice.Delta delta = choice.getDelta();
                if (delta == null) continue;
                String content = delta.getContent();
                String reasoningContent = delta.getReasoningContent();
                List<ChatCompletionResponse.Choice.Delta.ToolCallDelta> toolCalls = delta.getToolCalls();

                if (content != null && !content.isEmpty()) {
                    text.append(content);
                    streamingModelResponseHandler.onPartialResponse(content, handle);
                    checkInterruption(handle);
                }
                if (reasoningContent != null && !reasoningContent.isEmpty() && modelConfig.isReturnThinking()) {
                    thinking.append(reasoningContent);
                    streamingModelResponseHandler.onPartialThinking(reasoningContent, handle);
                    checkInterruption(handle);
                }

                if (toolCalls != null && !toolCalls.isEmpty()) {
                    for (ChatCompletionResponse.Choice.Delta.ToolCallDelta toolCall : toolCalls) {

                        Integer index = Objects.requireNonNullElse(toolCall.getIndex(), 0);

                        String toolCallId = toolCall.getId();
                        StreamingBuffer buffer = toolCallBuffer.computeIfAbsent(index, i -> new StreamingBuffer());
                        if (toolCallId != null) buffer.setId(toolCallId);

                        ChatCompletionResponse.Choice.Delta.ToolCallDelta.Function function = toolCall.getFunction();
                        String arguments = function == null ? null : function.getArguments();
                        String name = function == null ? null : function.getName();
                        if (name != null) buffer.setName(name);
                        buffer.appendArguments(arguments);

                        streamingModelResponseHandler.onPartialToolCall(index, toolCallId, name, arguments, handle);
                        checkInterruption(handle);
                    }
                }
            }
        }

        checkInterruption(handle);
        if (!receivedChoice || (!done && (finishReason == null || finishReason.isBlank()))) {
            throw new EOFException("Model stream ended before completion");
        }
        return finish(completionResponse, text, thinking, toolCallBuffer, finishReason);
    }

    /** Names the model and endpoint a request went to, so a failed call stays locatable. */
    private static String targetOf(TextModelConfig modelConfig, HttpRequest request) {
        return RequestTarget.describe(modelConfig.getModelName(), request.uri());
    }

    private static void checkInterruption(StreamingHandler handle) {
        if (Thread.currentThread().isInterrupted() || handle.isCancelled()) {
            throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "Model stream cancelled");
        }
    }

    private ChatResponseEntity finish(ChatCompletionResponse completionResponse,
                                      StringBuilder text,
                                      StringBuilder thinking,
                                      TreeMap<Integer, StreamingBuffer> toolCallBuffer,
                                      String finishReason) {
        aggregateResult(completionResponse, text, thinking, toolCallBuffer, finishReason);
        return responseSerializer.serialize(completionResponse);
    }

    private void aggregateResult(ChatCompletionResponse completionResponse,
                                 StringBuilder text,
                                 StringBuilder thinking,
                                 TreeMap<Integer, StreamingBuffer> toolCallBuffer,
                                 String finishReason) {

        List<ChatCompletionResponse.Choice> choices = completionResponse.getChoices();

        ChatCompletionResponse.Choice first;
        if (choices.isEmpty()) {
            first = new ChatCompletionResponse.Choice();
            choices.add(first);
        } else {
            first = choices.getFirst();
        }

        ChatCompletionResponse.Choice.Message message = first.getMessage();
        if (message == null) {
            message = new ChatCompletionResponse.Choice.Message();
            first.setMessage(message);
        }

        message.setContent(text.isEmpty() ? null : text.toString());
        message.setReasoningContent(thinking.isEmpty() ? null : thinking.toString());
        if (!toolCallBuffer.isEmpty()) {
            message.setToolCalls(toolCallBuffer.values().stream()
                    .map(StreamingBuffer::finish)
                    .toList());
        }

        first.setFinishReason(finishReason);
    }
}
