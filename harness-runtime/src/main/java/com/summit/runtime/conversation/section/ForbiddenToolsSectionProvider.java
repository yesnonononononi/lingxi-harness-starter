package com.summit.runtime.conversation.section;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.message.ContextSectionKind;

import java.util.List;
import java.util.Objects;

/**
 * The tools that are declared but blocked for this round.
 *
 * <p>The list is a state, not a hint: the model is told which names it must not call, so a rejected
 * call is a rule it was given rather than a surprise.
 */
public final class ForbiddenToolsSectionProvider implements ContextSectionProvider {

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.FORBIDDEN_TOOLS;
    }

    @Override
    public String heading() {
        return "## Forbidden Tools";
    }

    @Override
    public String render(ContextSectionSources sources) {
        ToolSpec toolSpec = sources.toolSpec();
        if (toolSpec == null || toolSpec.getForbiddenTools() == null || toolSpec.getForbiddenTools().isEmpty()) {
            return null;
        }
        List<String> names = toolSpec.getForbiddenTools().stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .toList();
        return names.isEmpty() ? null : String.join(", ", names);
    }
}
