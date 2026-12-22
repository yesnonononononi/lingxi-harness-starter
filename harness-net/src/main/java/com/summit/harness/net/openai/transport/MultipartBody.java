package com.summit.harness.net.openai.transport;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Builds a {@code multipart/form-data} body for the operations that upload a payload. */
public final class MultipartBody {

    private final String boundary = UUID.randomUUID().toString();
    private final List<java.net.http.HttpRequest.BodyPublisher> parts = new ArrayList<>();

    /** Adds one text field; a {@code null} value is skipped so callers can pass optional fields. */
    public MultipartBody text(String name, String value) {
        if (value == null) return this;
        parts.add(java.net.http.HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n"));
        return this;
    }

    /** Adds one binary field with an explicit filename so the provider can see the payload's kind. */
    public MultipartBody file(String name, String filename, String mimeType, byte[] bytes) {
        parts.add(java.net.http.HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + mimeType + "\r\n\r\n"));
        parts.add(java.net.http.HttpRequest.BodyPublishers.ofByteArray(bytes));
        parts.add(java.net.http.HttpRequest.BodyPublishers.ofString("\r\n"));
        return this;
    }

    /** Closes the body and returns what an {@code HttpRequest} needs to send it. */
    public Body build() {
        List<java.net.http.HttpRequest.BodyPublisher> closed = new ArrayList<>(parts);
        closed.add(java.net.http.HttpRequest.BodyPublishers.ofString("--" + boundary + "--\r\n"));
        return new Body("multipart/form-data; boundary=" + boundary,
                java.net.http.HttpRequest.BodyPublishers.concat(closed.toArray(java.net.http.HttpRequest.BodyPublisher[]::new)));
    }

    /** The finished request body together with the content type that describes it. */
    public record Body(String contentType, java.net.http.HttpRequest.BodyPublisher publisher) {
    }
}
