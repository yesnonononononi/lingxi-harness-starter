package com.summit.runtime.conversation.section;

import com.summit.core.conversation.message.ContextSectionKind;

/**
 * One renderable section of the per-round dynamic context block.
 *
 * <p>A provider owns its section end to end: the kind it fills, the heading printed in front of it
 * and the body under that heading. Rendering used to be a fixed list of private helpers inside the
 * assembler plus a switch that mapped a kind to its heading, so adding a section meant editing the
 * assembler in three places. A new section is now one more provider, and no caller enumerates the
 * kinds by hand.
 *
 * <p>Implementations must be stateless: one instance renders every execution that shares the
 * registry.
 */
public interface ContextSectionProvider {

    /** Which section this provider fills; the enum order is the render order of the block. */
    ContextSectionKind kind();

    /** Heading printed in front of the body, written as a Markdown heading (for example {@code "## Memory Prompt"}). */
    String heading();

    /**
     * Body text for this round, or {@code null} (or blank) when the section has nothing to say and
     * must not appear at all — an empty section is not a section.
     */
    String render(ContextSectionSources sources);
}
