package com.summit.runtime.conversation.section;

import com.summit.core.agent.ContextSpec;
import com.summit.core.conversation.message.ContextSectionKind;

import java.util.List;
import java.util.Objects;

/**
 * The full texts of the skills the application preloaded for this run.
 *
 * <p>Bodies only, joined in list order, exactly like the memory section: the application renders
 * each body with whatever framing its own {@code read_skill} output uses, so a preloaded text and
 * a loaded one read the same to the model.
 *
 * <p>Changes cost one appended block, never the cached prefix: the section is compared on its
 * rendered text, so an untouched skill text is free and an edited one arrives as the newest block.
 */
public final class SkillBodySectionProvider implements ContextSectionProvider {

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.SKILL_BODY;
    }

    @Override
    public String heading() {
        return "## Preloaded Skills";
    }

    @Override
    public String render(ContextSectionSources sources) {
        ContextSpec contextSpec = sources.contextSpec();
        List<String> bodies = contextSpec == null ? null : contextSpec.getSkillBodies();
        if (bodies == null || bodies.isEmpty()) {
            return null;
        }
        List<String> present = bodies.stream()
                .filter(Objects::nonNull)
                .filter(body -> !body.isBlank())
                .toList();
        return present.isEmpty() ? null : String.join("\n", present);
    }
}
