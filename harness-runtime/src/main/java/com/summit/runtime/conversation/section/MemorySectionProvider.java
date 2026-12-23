package com.summit.runtime.conversation.section;

import com.summit.core.agent.ContextSpec;
import com.summit.core.conversation.message.ContextSectionKind;

import java.util.List;
import java.util.Objects;

/**
 * The memory bodies the application asked to keep in force this round.
 *
 * <p>The section is the free-form one: the application decides what a body says, the framework
 * only frames the list. It sits behind the cached prefix because its content changes far more
 * often than the system prompt does.
 */
public final class MemorySectionProvider implements ContextSectionProvider {

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.MEMORY;
    }

    @Override
    public String heading() {
        return "## Memory Prompt";
    }

    @Override
    public String render(ContextSectionSources sources) {
        ContextSpec contextSpec = sources.contextSpec();
        List<String> memory = contextSpec == null ? null : contextSpec.getMemory();
        if (memory == null || memory.isEmpty()) {
            return null;
        }
        List<String> bodies = memory.stream()
                .filter(Objects::nonNull)
                .filter(body -> !body.isBlank())
                .toList();
        return bodies.isEmpty() ? null : String.join("\n", bodies);
    }
}
