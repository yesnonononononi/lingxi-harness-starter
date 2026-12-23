package com.summit.runtime.conversation.section;

import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.skill.SkillResume;

import java.util.List;

/**
 * The skill catalog: name, one-line description and entry path per skill, and the rule that a
 * summary is never enough to act on.
 *
 * <p>Bodies are deliberately absent here — a library of full instructions would eat the context
 * budget. The one exception is a skill the application preloaded, whose text arrives in
 * {@link ContextSectionKind#SKILL_BODY}: that is why the wording below says a full text already
 * present in the conversation needs no second load.
 */
public final class SkillCatalogSectionProvider implements ContextSectionProvider {

    private static final String INTRO = "If the user names a skill, or the task clearly matches a skill's description, call `read_skill` with that skill's exact entry path before taking any task action. "
            + "Load every applicable skill first, then follow its instructions in full. "
            + "The catalog below carries summaries only: never infer or act on a skill's instructions until you have loaded it. "
            + "If a skill's full text is already present in this conversation (for example, because the user invoked it directly), follow it and do not load it again. "
            + "Paths refer to the host-side Skill resources, independently of the execution workspace. "
            + "Read referenced files with the same tool, resolving references against the directory of the file that contains them.\n";

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.SKILL;
    }

    @Override
    public String heading() {
        return "## Skill Prompt";
    }

    @Override
    public String render(ContextSectionSources sources) {
        List<SkillResume> skills = sources.skills();
        if (skills.isEmpty()) {
            return null;
        }
        StringBuilder body = new StringBuilder(INTRO);
        for (SkillResume skill : skills) {
            body.append("\n- ").append(skill.name()).append(": ")
                    .append(SectionText.truncateDescription(skill.description()));
            if (skill.path() != null && !skill.path().isBlank()) {
                body.append("\n  Entry path: ").append(skill.path());
            }
        }
        return body.toString();
    }
}
