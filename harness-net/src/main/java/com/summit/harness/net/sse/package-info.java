/**
 * Server-Sent Events frame parsing, shared by every streaming client in this module.
 *
 * <p>{@link com.summit.harness.net.sse.SseEventReader} turns a character stream into {@link com.summit.harness.net.sse.SseFrame} values: one
 * frame per blank line, {@code data:} lines joined with {@code '\n'}, comment lines kept as a
 * heartbeat signal instead of being dropped. The package depends on the JDK alone and knows nothing
 * about any provider's payload format, so the caller decides what a frame means.</p>
 */
package com.summit.harness.net.sse;
