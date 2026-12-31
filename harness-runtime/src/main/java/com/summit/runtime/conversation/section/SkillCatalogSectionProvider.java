package com.summit.runtime.conversation.section;

import com.summit.core.compact.Tokenizer;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.skill.SkillResume;

import java.util.ArrayList;
import java.util.List;

/**
 * The skill catalog: name, one-line summary and the rule that a summary is never enough to act on.
 *
 * <p>Bodies are deliberately absent here — a library of full instructions would eat the context
 * budget. The one exception is a skill the application preloaded, whose text arrives in
 * {@link ContextSectionKind#SKILL_BODY}: that is why the wording below says a full text already
 * present in the conversation needs no second load.</p>
 *
 * <p><b>How much of the library is listed.</b> The section is budgeted rather than counted: it may
 * spend {@value #BUDGET_RATIO} of the frozen context window ({@link SectionTokenBudget}) on its
 * whole body, so a wider window lists more of the library and a narrower one lists less. The names
 * are paid for first — a name is never cut, so an entry that does not fit is left out and the list
 * ends there — and what the names leave over is split evenly across the listed entries as the
 * per-description token ceiling. A description is additionally cut at
 * {@value #MAX_DESCRIPTION_LENGTH} characters, so a generous window cannot turn a summary into a
 * paragraph. Both ceilings only ever shorten a description; an entry that fits is printed as
 * declared.</p>
 */
public final class SkillCatalogSectionProvider implements ContextSectionProvider {

    /** Share of the frozen context window the whole section may spend. */
    static final double BUDGET_RATIO = 0.01;

    /** Character ceiling of one description, whatever budget is left over. */
    static final int MAX_DESCRIPTION_LENGTH = 250;

    /** Between a name and its description; counted in the entry's name cost. */
    private static final String NAME_SEPARATOR = ": ";

    private static final String INTRO = "If the user names a skill, or the task clearly matches a skill's description, call `read_skill` with that skill's name before taking any task action. "
            + "Load every applicable skill first, then follow its instructions in full. "
            + "The catalog below carries summaries only: never infer or act on a skill's instructions until you have loaded it. "
            + "If a skill's full text is already present in this conversation (for example, because the user invoked it directly), follow it and do not load it again. "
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
        SectionTokenBudget budget = sources.budget();
        Tokenizer tokenizer = budget.tokenizer();
        // The intro belongs to the section, so it is paid for before any entry.
        int remaining = budget.share(BUDGET_RATIO) - tokenizer.countText(INTRO);
        if (remaining <= 0) {
            return INTRO;
        }
        List<SkillResume> listed = new ArrayList<>();
        int nameTokens = 0;
        for (SkillResume skill : skills) {
            int cost = tokenizer.countText(nameEntry(skill));
            if (nameTokens + cost > remaining) {
                break;
            }
            listed.add(skill);
            nameTokens += cost;
        }
        if (listed.isEmpty()) {
            return INTRO;
        }
        int descriptionTokens = (remaining - nameTokens) / listed.size();
        StringBuilder body = new StringBuilder(INTRO);
        for (SkillResume skill : listed) {
            String description = descriptionOf(skill, descriptionTokens, tokenizer);
            body.append(description.isEmpty() ? nameOnly(skill) : nameEntry(skill) + description);
        }
        return body.toString();
    }

    /** One entry's name alone: the line break, the marker and the name. */
    private static String nameOnly(SkillResume skill) {
        return "\n- " + skill.name();
    }

    /** What one entry's name costs: the line break, the marker, the name and the separator before a description. */
    private static String nameEntry(SkillResume skill) {
        return nameOnly(skill) + NAME_SEPARATOR;
    }

    /** One entry's description inside {@code maxTokens}, or an empty string when there is none to print. */
    private static String descriptionOf(SkillResume skill, int maxTokens, Tokenizer tokenizer) {
        if (maxTokens <= 0) {
            return "";
        }
        String description = SectionText.truncateChars(skill.description(), MAX_DESCRIPTION_LENGTH);
        if (description.isEmpty()) {
            return "";
        }
        return SectionText.truncateToTokens(description, maxTokens, tokenizer).strip();
    }
}
