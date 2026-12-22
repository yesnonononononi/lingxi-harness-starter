package com.summit.harness.net.transport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import com.summit.core.model.streaming.StreamingHandler;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One streamed model call.
 *
 * <p>The session owns what a stream needs to be cancelled safely: the virtual thread that reads it,
 * the response body as the one handle that unblocks a pending read, and a three-state machine that
 * decides whether a callback still has a listener. What the protocol does with the bytes is the
 * caller's {@link BodyReader}; nothing protocol-specific lives here.</p>
 *
 * <p>Cancellation is an instruction, not an outcome. Once {@link #cancel()} ran, the session reports
 * nothing further: the caller that cancelled already knows why, and a failure read out of a stream
 * it closed itself would otherwise be mistaken for a transport error worth retrying.</p>
 */
public final class StreamingSession implements StreamingHandler {

    /** Reads one protocol stream and returns the response it adds up to. */
    @FunctionalInterface
    public interface BodyReader {

        /**
         * @param body   the response body, positioned at the first frame
         * @param handle the cancel handle this session is, so a reader can stop early
         * @return the response assembled from the stream
         * @throws IOException when the stream cannot be read
         */
        ChatResponseEntity read(InputStream body, StreamingHandler handle) throws IOException;
    }

    private enum State { ACTIVE, CANCELLED, FINISHED }

    private final HttpClient client;
    private final StreamingChatResponseHandler handler;
    private final ObjectMapper json;
    private final String label;
    private final String target;
    private final BodyReader reader;
    private final AtomicReference<State> state = new AtomicReference<>(State.ACTIVE);
    private final AtomicReference<InputStream> body = new AtomicReference<>();
    private Thread worker;

    /**
     * @param client  client the request is sent with
     * @param handler callbacks the stream reports to
     * @param json    mapper that reads the provider's error document; may be {@code null}
     * @param label   what a failure names, for example {@code Anthropic request}
     * @param target  model and endpoint the request goes to, or {@code null}
     * @param reader  protocol-specific reader of the stream
     */
    public StreamingSession(HttpClient client, StreamingChatResponseHandler handler, ObjectMapper json,
                            String label, String target, BodyReader reader) {
        this.client = client;
        this.handler = handler;
        this.json = json;
        this.label = label;
        this.target = target;
        this.reader = reader;
    }

    /**
     * Opens the stream and hands the caller its cancel handle before the first frame arrives.
     *
     * @param request the prepared request, whose response is read as a stream
     */
    public void start(HttpRequest request) {
        worker = Thread.ofVirtual().unstarted(() -> run(request));
        handler.onStreamStart(this);
        if (!isCancelled()) worker.start();
    }

    @Override
    public void cancel() {
        if (!state.compareAndSet(State.ACTIVE, State.CANCELLED)) return;
        if (worker != null) worker.interrupt();
        InputStream input = body.getAndSet(null);
        if (input == null) return;
        try {
            input.close();
        } catch (IOException ignored) {
            // The stream is being abandoned; a failing close changes nothing that matters.
        }
    }

    @Override
    public boolean isCancelled() {
        return state.get() == State.CANCELLED;
    }

    private void run(HttpRequest request) {
        if (isCancelled()) return;
        ChatResponseEntity result;
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                body.set(input);
                if (isCancelled()) return;
                if (response.statusCode() != 200) {
                    // Read the error document: a 429 carrying a billing code is terminal, and that
                    // decision cannot be made from the status alone.
                    String errorBody = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    throw ProviderErrors.failure(label, response.statusCode(), errorBody, json, target);
                }
                result = reader.read(input, this);
            } finally {
                body.set(null);
            }
        } catch (JsonProcessingException error) {
            fail(new NonRetriableModelException(label + " returned invalid JSON", error));
            return;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            fail(new NonRetriableModelException(label + " interrupted", error));
            return;
        } catch (IOException error) {
            fail(new RetriableModelException(label + " transport failed", error));
            return;
        } catch (RuntimeException | Error error) {
            fail(error);
            return;
        }
        if (state.compareAndSet(State.ACTIVE, State.FINISHED)) handler.onFinalResponse(result);
    }

    private void fail(Throwable error) {
        if (isCancelled()) return;
        if (state.compareAndSet(State.ACTIVE, State.FINISHED)) handler.onError(error);
    }
}
