package openAi;



import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import com.summit.core.model.streaming.StreamingHandler;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import transport.ModelEndpoints;
import transport.ProviderErrors;
import transport.RequestTarget;
import sse.SseEventReader;
import sse.SseFrame;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;


@RequiredArgsConstructor
public class ModelChatResolver {

    /** What a failure names; the model and endpoint follow it. */
    private static final String PREFIX = "Model request";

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

    public ChatResponseEntity resolve(HttpClient httpClient,
                                      TextModelConfig modelConfig,
                                      ChatRequestEntity chatRequestEntity,
                                      ExecutionControlSignal signal,
                                      StreamingChatResponseHandler streamingModelResponseHandler

    ) {

        boolean stream = modelConfig.isStream();

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(ModelEndpoints.resolve(modelConfig, "Chat"));
        if (modelConfig.getApiKey() != null) builder.header("Authorization", "Bearer " + modelConfig.getApiKey());
        transport.ModelHttpHeaders.apply(builder, modelConfig.headersOrEmpty(),
                chatRequestEntity == null ? java.util.Map.of() : chatRequestEntity.headersOrEmpty());
        builder.setHeader("Content-Type", "application/json");

        if (modelConfig.getTimeout() != null) builder.timeout(modelConfig.getTimeout());

        HttpRequest httpRequest = builder
                .POST(HttpRequest.BodyPublishers.ofString(this.requestBodyFactory.build(chatRequestEntity, modelConfig), StandardCharsets.UTF_8))
                .build();
        try {

            if (stream) {
                this.streaming(httpClient, httpRequest, signal, streamingModelResponseHandler,modelConfig);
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

    public void streaming(HttpClient httpClient,
                          HttpRequest httpRequest,
                          ExecutionControlSignal signal,
                          StreamingChatResponseHandler streamingModelResponseHandler,
                          TextModelConfig modelConfig
    ) throws IOException, InterruptedException {

        TreeMap<Integer, StreamingBuffer> toolCallBuffer = new TreeMap<>();

        ChatCompletionResponse completionResponse = new ChatCompletionResponse();

        StringBuilder text = new StringBuilder();

        StringBuilder thinking = new StringBuilder();

        checkInterruption(signal, null);

        HttpResponse<InputStream> streamHttpResponse;

        try {
            streamHttpResponse = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "Model stream interrupted");
        }
        StreamingHandler streamingHandler = buildStreamingHandler(streamHttpResponse);

        String finishReason = null;

        if (streamHttpResponse.statusCode() != 200) {
            try (InputStream body = streamHttpResponse.body()) {
                String errorBody = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                throw ProviderErrors.failure(PREFIX, streamHttpResponse.statusCode(), errorBody, JSON,
                        targetOf(modelConfig, httpRequest));
            }
        }

        try (SseEventReader reader = new SseEventReader(
                new InputStreamReader(streamHttpResponse.body(), StandardCharsets.UTF_8))) {

            boolean done = false, receivedChoice = false;

            checkInterruption(signal, streamingHandler);
            while (true) {
                ChatCompletionResponse.Choice choice;

                checkInterruption(signal, streamingHandler);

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
                    throw ProviderErrors.streamFailure(PREFIX, response.getError(),
                            targetOf(modelConfig, httpRequest));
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
                    streamingModelResponseHandler.onPartialResponse(content, streamingHandler);
                    checkInterruption(signal, streamingHandler);
                }
                if (reasoningContent != null && !reasoningContent.isEmpty() && modelConfig.isReturnThinking()) {
                    thinking.append(reasoningContent);
                    streamingModelResponseHandler.onPartialThinking(reasoningContent, streamingHandler);
                    checkInterruption(signal, streamingHandler);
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

                        streamingModelResponseHandler.onPartialToolCall(index, toolCallId, name, arguments, streamingHandler);
                        checkInterruption(signal, streamingHandler);
                    }
                }


            }

            checkInterruption(signal, streamingHandler);
            if (!receivedChoice || (!done && (finishReason == null || finishReason.isBlank()))) {
                throw new EOFException("Model stream ended before completion");
            }

        } catch (IOException e) {
            checkInterruption(signal, streamingHandler);
            throw new RetriableModelException(e.getMessage(), e);
        }

        checkInterruption(signal, streamingHandler);
        end(completionResponse, text, thinking, toolCallBuffer, finishReason, streamingModelResponseHandler);
    }

    /** Names the model and endpoint a request went to, so a failed call stays locatable. */
    private static String targetOf(TextModelConfig modelConfig, HttpRequest request) {
        return RequestTarget.describe(modelConfig.getModelName(), request.uri());
    }

    private static void checkInterruption(ExecutionControlSignal signal, StreamingHandler streamingHandler) {
        if (signal != null) signal.checkInterruption();
        if (Thread.currentThread().isInterrupted() || (streamingHandler != null && streamingHandler.isCancelled())) {
            throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "Model stream cancelled");
        }
    }

    private void end(ChatCompletionResponse completionResponse,
                     StringBuilder text,
                     StringBuilder thinking,
                     TreeMap<Integer, StreamingBuffer> toolCallBuffer,
                     String finishReason,
                     StreamingChatResponseHandler streamingModelResponseHandler
    ){
        this.aggregateResult(completionResponse,text,thinking,toolCallBuffer,finishReason);
        streamingModelResponseHandler.onFinalResponse(responseSerializer.serialize(completionResponse));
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


    private static StreamingHandler buildStreamingHandler(HttpResponse<InputStream> streamHttpResponse) {
        AtomicBoolean canceled = new AtomicBoolean(false);

        return new StreamingHandler() {

            @Override
            public void cancel() {
                if (!canceled.compareAndSet(false, true)) return;
                try {
                    streamHttpResponse.body().close();
                } catch (IOException ignore) {
                }
            }

            @Override
            public boolean isCancelled() {
                return canceled.get();
            }
        };
    }


}
