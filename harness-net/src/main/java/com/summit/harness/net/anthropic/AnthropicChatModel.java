package com.summit.harness.net.anthropic;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import lombok.RequiredArgsConstructor;
import com.summit.harness.net.transport.ModelEndpoints;
import com.summit.harness.net.transport.ModelHttpRequests;
import com.summit.harness.net.transport.ProviderErrors;
import com.summit.harness.net.transport.RequestTarget;
import com.summit.harness.net.transport.StreamingSession;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

@RequiredArgsConstructor
public class AnthropicChatModel implements ChatModel {

    /** Timeout of a call whose configuration states none: a chat request never waits forever. */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(3);

    private static final Map<String, String> MESSAGE_HEADERS = Map.of("anthropic-version", "2023-06-01");

    /** A streamed Messages call asks for Server-Sent Events next to its version header. */
    private static final Map<String, String> STREAM_HEADERS = Map.of("anthropic-version", "2023-06-01",
            "Accept", "text/event-stream");

    private final TextModelConfig modelConfig;
    private final HttpClient httpClient;
    private final ObjectMapper JSON;

    @Override
    public ChatResponseEntity chat(ChatRequestEntity request) {
        try {
            Built built = buildRequest(request, false);
            HttpResponse<String> response = httpClient.send(built.http(), HttpResponse.BodyHandlers.ofString());
            checkStatus(response.statusCode(), response.body(), JSON, built.target());
            return ResponseSerializer.serialize(JSON.readTree(response.body()), JSON,
                    modelConfig.isReturnThinking(), built.thinkingBinding());
        } catch (JsonProcessingException error) {
            throw new NonRetriableModelException("Invalid Anthropic request or response JSON", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new NonRetriableModelException("Anthropic request interrupted", error);
        } catch (IOException error) {
            throw new RetriableModelException("Anthropic transport failed", error);
        }
    }

    @Override
    public void chat(ChatRequestEntity request, StreamingChatResponseHandler handler) {
        Built built;
        try {
            built = buildRequest(request, true);
        } catch (JsonProcessingException error) {
            handler.onError(new NonRetriableModelException("Invalid Anthropic request JSON", error));
            return;
        } catch (RuntimeException error) {
            handler.onError(error);
            return;
        }
        new StreamingSession(httpClient, handler, JSON, "Anthropic request", built.target(),
                new AnthropicStreaming(JSON, handler, modelConfig.isReturnThinking(), built.thinkingBinding())::read)
                .start(built.http());
    }

    /** A ready-to-send request: its HTTP form, its thinking fingerprint and how to name it in a log. */
    private record Built(HttpRequest http, String thinkingBinding, String target) {
    }

    private Built buildRequest(ChatRequestEntity request, boolean stream) throws JsonProcessingException {
        AnthropicModelRequest body = AnthropicModelRequest.from(request, modelConfig, JSON);
        body.setStream(stream);
        HttpRequest http = ModelHttpRequests.post(modelConfig, ModelEndpoints.resolve(modelConfig, "Anthropic"),
                        stream ? STREAM_HEADERS : MESSAGE_HEADERS,
                        request == null ? Map.of() : request.headersOrEmpty(), DEFAULT_TIMEOUT)
                .setHeader("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
        return new Built(http, AnthropicThinkingBinding.fingerprint(modelConfig.getModelName(), body.getTools()),
                RequestTarget.describe(modelConfig.getModelName(), http.uri()));
    }

    /**
     * Classifies a failed Messages API response.
     *
     * <p>Anthropic answers 429 both for a rate limit a retry can ride out and for an account that has
     * run out of budget; the provider's own error code separates the two, so the classification lives
     * in {@link ProviderErrors} next to the other protocols' rather than in a copy per adapter.</p>
     *
     * @param status HTTP status of the response
     * @param body   response body, carrying the provider's error type and message; may be null
     * @param json   mapper that reads the error document
     * @param target model and endpoint the request went to, so a bare provider refusal stays locatable
     */
    static void checkStatus(int status, String body, ObjectMapper json, String target) {
        ProviderErrors.throwIfFailed("Anthropic request", status, body, json, target);
    }
}
