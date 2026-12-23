package com.summit.runtime.conversation;

import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.conversation.message.ContextSectionMark;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.skill.SkillResume;
import com.summit.core.workspace.WorkspaceOptions;
import com.summit.runtime.conversation.section.ContextSectionRegistry;
import com.summit.runtime.conversation.section.ContextSectionSources;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Renders everything that changes from round to round — MCP résumés, skills and memory — as one
 * user message.
 *
 * <p>These sections used to live in the leading system message. They change far more often than the
 * system prompt does, so keeping them there invalidated the prompt cache (system prompt + tool
 * definitions) on every change. Parked in a user message they sit <em>behind</em> the cached
 * prefix, and the client only pays for the tail.</p>
 *
 * <p><b>What this class does, and what it does not.</b> Framing, ordering and the span marks are
 * here; the body and heading of each section belong to its provider (see
 * {@link ContextSectionRegistry}). That split is what makes a new section one more provider instead
 * of another branch in this class.</p>
 *
 * <p>Each section is also marked with the span its body occupies in the rendered text, so the audit
 * can re-count it on its own boundary instead of reporting the block as one opaque figure.</p>
 */
public class ContextDynamicAssembler {
    public static final String LABEL = "<context>";
    /**
     * Closes the block, so the snapshot has an end the model can see.
     *
     * <p>Without it the last section ran straight into the user's own turn: a provider that merges
     * two adjacent user messages turns the block and the request into one stretch of text, and a
     * one-line request sitting behind a declarative tail such as {@code Access mode: X} was read as
     * the last line of the snapshot and never answered.</p>
     */
    public static final String CLOSE_LABEL = "</context>";
    public static final String CLEARED_BODY = "(none)";

    /**
     * How to read this block and the older ones still sitting in the history.
     *
     * <p>A change is answered by appending a new block, never by rewriting the previous one, so a
     * long conversation holds several snapshots whose values contradict each other — the model was
     * left to infer "the newest wins" from position alone. Stating it turns a lucky guess into a
     * rule; it is also the only place that says a forbidden tool is declared-but-blocked and that
     * {@link #CLEARED_BODY} means "nothing to apply" rather than a literal value.</p>
     *
     * <p>Constant by design: it belongs to no {@code ContextSectionKind}, so it takes no part in
     * the section diff and can never cause a block of its own. Only a block that is being written
     * anyway pays for it.</p>
     */
    public static final String LEGEND = "Per-round snapshot: when this conversation holds several "
            + "<context> blocks, the newest wins and the earlier ones are superseded — re-read a section "
            + "instead of assuming its earlier value still holds. A tool listed under Forbidden Tools is "
            + "declared but blocked for this round, and calling it is rejected; a section reading (none) "
            + "has nothing to apply. A block ends at `</context>`: everything after that tag belongs to "
            + "the user's own message, not to the snapshot.";

    /**
     * Renders all non-empty dynamic sections (including volatile workspace options and tool
     * blacklist) into one {@code <context>} message, or {@code null} when nothing is present.
     *
     * <p>The one call for "give me this round's block". {@link #renderSections} and
     * {@link #assembleSections} stay separate for the runtime, which has to diff the sections before
     * rendering anything — not an overload of this method, but the two halves it is built from.</p>
     */
    @Builder(builderMethodName = "builder", builderClassName = "AssembleBuilder")
    public static @Nullable UserMessageEntity assemble(ContextSpec contextSpec, McpToolScope scope,
                                                       List<SkillResume> skills,
                                                       @Nullable WorkspaceOptions workspaceOptions,
                                                       @Nullable ToolSpec toolSpec) {
        return assemble(sourcesOf(contextSpec, scope, skills, workspaceOptions, toolSpec),
                ContextSectionRegistry.defaults());
    }

    /** The same block, rendered from the sections the application registered. */
    public static @Nullable UserMessageEntity assemble(ContextSectionSources sources,
                                                       ContextSectionRegistry registry) {
        return assembleSections(registry.render(sources), registry);
    }

    /** Renders each non-empty dynamic category into its section body, keyed by {@link ContextSectionKind}. */
    @Builder(builderMethodName = "sectionsBuilder", builderClassName = "SectionsBuilder")
    public static Map<ContextSectionKind, String> renderSections(ContextSpec contextSpec, McpToolScope scope,
                                                                 List<SkillResume> skills,
                                                                 @Nullable WorkspaceOptions workspaceOptions,
                                                                 @Nullable ToolSpec toolSpec) {
        return renderSections(sourcesOf(contextSpec, scope, skills, workspaceOptions, toolSpec),
                ContextSectionRegistry.defaults());
    }

    /** The same rendering, from the sections the application registered. */
    public static Map<ContextSectionKind, String> renderSections(ContextSectionSources sources,
                                                                 ContextSectionRegistry registry) {
        return registry.render(sources);
    }

    /**
     * The sources of one request. The tool registry is deliberately left out: the convenience
     * overloads that call this render without one, so a deferred-tool entry falls back to its name.
     */
    private static ContextSectionSources sourcesOf(@Nullable ContextSpec contextSpec, McpToolScope scope,
                                                   List<SkillResume> skills,
                                                   @Nullable WorkspaceOptions workspaceOptions,
                                                   @Nullable ToolSpec toolSpec) {
        return new ContextSectionSources(contextSpec, scope, skills, workspaceOptions, toolSpec, null);
    }

    /**
     * Assembles the given section bodies in canonical {@link ContextSectionKind} order and closes the
     * block with {@link #CLOSE_LABEL}, or returns {@code null} if empty.
     */
    public static @Nullable UserMessageEntity assembleSections(Map<ContextSectionKind, String> bodies) {
        return assembleSections(bodies, ContextSectionRegistry.defaults());
    }

    /**
     * The same assembly with the headings of the given registry, for a caller that renders its own
     * sections.
     */
    public static @Nullable UserMessageEntity assembleSections(Map<ContextSectionKind, String> bodies,
                                                               ContextSectionRegistry registry) {
        if (bodies == null || bodies.isEmpty()) {
            return null;
        }
        StringBuilder text = new StringBuilder(LABEL);
        text.append('\n').append(LEGEND);
        List<ContextSectionMark> marks = new ArrayList<>(bodies.size());
        for (ContextSectionKind kind : ContextSectionKind.values()) {
            String body = bodies.get(kind);
            if (body == null || body.isBlank()) {
                continue;
            }
            text.append("\n\n").append(registry.headingOf(kind)).append('\n');
            int start = text.length();
            text.append(body);
            marks.add(new ContextSectionMark(kind, start, body.length()));
        }
        if (marks.isEmpty()) {
            return null;
        }
        // The closing tag is appended after every mark is taken, so section spans never include it.
        text.append('\n').append(CLOSE_LABEL);
        return UserMessageEntity.from(text.toString()).markContextContract().withContextSections(marks);
    }

    /**
     * Collects the latest rendered body for each {@link ContextSectionKind} from {@code messages[0..endExclusive)}.
     * Shared by per-round diffing and compaction merging so baseline extraction lives in one place.
     */
    public static Map<ContextSectionKind, String> latestSections(List<Message> messages, int endExclusive) {
        Map<ContextSectionKind, String> latest = new EnumMap<>(ContextSectionKind.class);
        int limit = Math.min(endExclusive, messages.size());
        for (int i = 0; i < limit; i++) {
            if (!(messages.get(i) instanceof UserMessageEntity user) || !user.hasContextContract()) {
                continue;
            }
            String text = user.text();
            for (ContextSectionMark mark : user.contextSections()) {
                int end = mark.start() + mark.length();
                if (mark.start() >= 0 && end <= text.length()) {
                    latest.put(mark.kind(), text.substring(mark.start(), end));
                }
            }
        }
        return latest;
    }
}
