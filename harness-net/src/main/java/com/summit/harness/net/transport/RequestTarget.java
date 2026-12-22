package com.summit.harness.net.transport;

import java.net.URI;

/**
 * How a failure names the address it called.
 *
 * <p>A provider message such as {@code permission_error: the request was refused} says nothing about
 * which model on which endpoint answered it, and one installation may reach several relays, which
 * makes that the only question worth asking.</p>
 */
public final class RequestTarget {

    private RequestTarget() {
    }

    /**
     * Describes the model and endpoint of one request.
     *
     * <p>The query string is dropped, not echoed: a relay may carry its credential there.</p>
     *
     * @param modelName model the request named, may be {@code null}
     * @param uri       endpoint the request went to
     * @return the description carried in a failure message
     */
    public static String describe(String modelName, URI uri) {
        if (uri == null) return "model=" + modelName;
        String host = uri.getHost();
        String endpoint = host == null ? uri.getRawPath()
                : uri.getScheme() + "://" + host + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + uri.getRawPath();
        return "model=" + modelName + ", endpoint=" + endpoint;
    }
}
