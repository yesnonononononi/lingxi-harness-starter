package com.summit.runtime.model.bindings;

import com.summit.core.model.ModelInvokerBinding;

import java.util.List;

/**
 * The bindings every deployment needs, so a gateway can be assembled without Spring.
 *
 * <p>An application that adds a command to an existing model interface adds one binding; it does not
 * have to restate these five, and it cannot accidentally drop one.</p>
 */
public final class StandardInvokerBindings {

    private StandardInvokerBindings() {
    }

    public static List<ModelInvokerBinding<?, ?, ?, ?>> all() {
        return List.of(
                new ChatModelInvokerBinding(),
                new ImageModelInvokerBinding(),
                new ImageEditModelInvokerBinding(),
                new SpeechAudioModelInvokerBinding(),
                new TranscriptionAudioModelInvokerBinding());
    }
}
