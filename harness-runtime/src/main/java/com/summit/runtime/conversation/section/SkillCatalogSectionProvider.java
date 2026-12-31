package com.summit.runtime.conversation.section;

import com.summit.core.compact.Tokenizer;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.skill.SkillResume;

import java.util.ArrayList;
import java.util.Collections;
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
 * whole body, so a wider window lists more of the library and a narrower one lists less. The intro
 * is paid for first, then the entries in catalog order: each one reserves its name and — when it
 * declares a summary — {@value #MIN_DESCRIPTION_TOKENS} tokens of that summary, so a listed entry
 * always arrives with enough of its summary to match the task against. The first entry that cannot
 * pay that reserve ends the list; a name is never cut.</p>
 *
 * <p><b>What the names leave over.</b> The remaining tokens flow to the summaries by
 * water-filling: a summary that costs less than an even split keeps its full text, and the tokens
 * it does not use go to the longer ones, which all share the same ceiling. The ceiling is finally
 * capped by {@value #MAX_DESCRIPTION_LENGTH} characters, so a generous window cannot turn a summary
 * into a paragraph. Both ceilings only ever shorten a summary; an entry that fits is printed as
 * declared.</p>
 *
 * <p><b>When the window is too narrow.</b> A section that cannot afford the intro plus one entry
 * renders nothing at all: the wording promised a catalog below it, which an empty list would
 * contradict, and the rules it carries are about entries the model cannot see. The tool itself is
 * still declared, and a preloaded skill still arrives in the conversation either way.</p>
 */
public final class SkillCatalogSectionProvider implements ContextSectionProvider {

    /** Share of the frozen context window the whole section may spend. */
    static final double BUDGET_RATIO = 0.01;

    /** Character ceiling of one description, whatever budget is left over. */
    static final int MAX_DESCRIPTION_LENGTH = 250;

    /**
     * Tokens an entry reserves for its description before it may be listed.
     *
     * <p>A summary cut below this reads as neither a sentence nor a keyword, and the model has to
     * load the full text before acting on a summary anyway: an entry that cannot afford a readable
     * summary is left out instead of listed bare.</p>
     */
    static final int MIN_DESCRIPTION_TOKENS = 16;

    /** Between a name and its description; counted in the entry's name cost. */
    private static final String NAME_SEPARATOR = ": ";

    static final String INTRO = "If the user names a skill, or the task clearly matches a skill's description, call `read_skill` with that skill's name before taking any task action. "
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
            return null;
        }
        List<Entry> listed = new ArrayList<>();
        int nameTokens = 0;
        int reservedDescription = 0;
        for (SkillResume skill : skills) {
            Entry entry = Entry.of(skill, tokenizer);
            int reserve = Math.min(entry.descriptionTokens(), MIN_DESCRIPTION_TOKENS);
            if (nameTokens + reservedDescription + entry.nameTokens() + reserve > remaining) {
                break;
            }
            listed.add(entry);
            nameTokens += entry.nameTokens();
            reservedDescription += reserve;
        }
        if (listed.isEmpty()) {
            return null;
        }
        int ceiling = descriptionCeiling(listed, remaining - nameTokens);
        StringBuilder body = new StringBuilder(INTRO);
        for (Entry entry : listed) {
            body.append(entry.nameOnly());
            if (entry.description().isEmpty()) {
                continue;
            }
            body.append(NAME_SEPARATOR)
                    .append(SectionText.truncateToTokens(entry.description(), ceiling, tokenizer).strip());
        }
        return body.toString();
    }

    /**
     * The token ceiling shared by the listed descriptions: the most a summary may spend when the
     * tokens short summaries do not use flow on to the long ones.
     *
     * <p>A summary that costs no more than an even split keeps all of it, and only the longer ones
     * share the ceiling that is left. That way no budget is dropped and no entry is favoured by
     * being declared earlier. Every entry with a summary keeps at least
     * {@link #MIN_DESCRIPTION_TOKENS}, because the listing reserved that much for it.</p>
     *
     * @param listed the listed entries, in catalog order
     * @param pool   tokens left for descriptions once the names are paid for
     * @return the token ceiling of one description, or {@link Integer#MAX_VALUE} when every summary fits
     */
    private static int descriptionCeiling(List<Entry> listed, int pool) {
        List<Integer> costs = new ArrayList<>();
        for (Entry entry : listed) {
            if (entry.descriptionTokens() > 0) {
                costs.add(entry.descriptionTokens());
            }
        }
        Collections.sort(costs);
        int left = pool;
        int sharing = costs.size();
        for (int cost : costs) {
            int even = left / sharing;
            if (cost > even) {
                return even;
            }
            left -= cost;
            sharing--;
        }
        return Integer.MAX_VALUE;
    }

    /** One listed Skill, measured once: the name line as printed and the summary cut to its character ceiling. */
    private record Entry(String nameOnly, String description, int nameTokens, int descriptionTokens) {

        static Entry of(SkillResume skill, Tokenizer tokenizer) {
            String nameOnly = "\n- " + skill.name();
            String description = SectionText.truncateChars(skill.description(), MAX_DESCRIPTION_LENGTH);
            if (description.isEmpty()) {
                return new Entry(nameOnly, "", tokenizer.countText(nameOnly), 0);
            }
            return new Entry(nameOnly, description,
                    tokenizer.countText(nameOnly + NAME_SEPARATOR), tokenizer.countText(description));
        }
    }
}
