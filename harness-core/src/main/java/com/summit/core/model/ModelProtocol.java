package com.summit.core.model;


/**
 * Wire protocol a model speaks.
 *
 * <p>Routing used to key off a provider <em>name</em>, which made the name carry three unrelated
 * facts at once — who implements the call, which wire format it speaks, and (by string matching a
 * model name) what the caller probably meant. Only the wire format actually selects an
 * implementation, so a configuration states it and nothing else is inferred.</p>
 */
public enum ModelProtocol {

    /** OpenAI-compatible {@code /chat/completions}, images and audio. */
    OPENAI,

    /** Anthropic Messages API. */
    ANTHROPIC
}
