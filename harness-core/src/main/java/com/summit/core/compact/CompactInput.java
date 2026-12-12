package com.summit.core.compact;

import com.summit.core.conversation.message.Message;

import java.util.List;

/**
 * What one compaction asks the compact model to work on, before it is rendered into a request.
 *
 * <p>It exists so {@link CompactInputCustomizer} can change both halves of the input: which history
 * the model summarizes, and the extra rules it is given for this particular session.</p>
 *
 * @param messages     the history to render as the compact model's input; immutable — a customizer
 *                     returns a new list rather than editing this one in place
 * @param instructions extra rules appended to the compaction system prompt, blank when none
 */
public record CompactInput(List<Message> messages, String instructions) {

    public CompactInput {
        messages = List.copyOf(messages);
        instructions = instructions == null ? "" : instructions.strip();
    }

    public static CompactInput of(List<Message> messages) {
        return new CompactInput(messages, "");
    }

    /** The same history under different rules; a blank argument drops the extra rules. */
    public CompactInput withInstructions(String extraRules) {
        return new CompactInput(messages, extraRules);
    }
}
