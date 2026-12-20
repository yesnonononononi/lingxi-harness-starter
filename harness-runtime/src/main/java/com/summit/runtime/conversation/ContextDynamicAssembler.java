package com.summit.runtime.conversation;

import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.conversation.message.ContextSectionMark;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpResume;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.prompt.EnvironmentFormatter;
import com.summit.core.skill.SkillResume;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Renders everything that changes from round to round — MCP résumés, skills and memory — as one
 * user message.
 *
 * <p>These sections used to live in the leading system message. They change far more often than the
 * system prompt does, so keeping them there invalidated the prompt cache (system prompt + tool
 * definitions) on every change. Parked in a user message they sit <em>behind</em> the cached
 * prefix, and the client only pays for the tail.</p>
 *
 * <p>Sections keep their own line structure: the model reads headings and list items, and folding
 * the whole document onto one line — which is what a blanket whitespace normalisation used to do —
 * throws that structure away. Only single-line fields (a description inside a list entry) are
 * collapsed, so one entry cannot break the list.</p>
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

    private static final String MCP_TITLE = "\n\n## MCP Tools\n";
    private static final String SKILL_TITLE = "\n\n## Skill Prompt\n";
    private static final String MEMORY_TITLE = "\n\n## Memory Prompt\n";
    private static final String PERMISSION_TITLE = "\n\n## Workspace Permission\n";
    private static final String ENVIRONMENT_TITLE = "\n\n## Workspace Environment\n";
    private static final String FORBIDDEN_TOOLS_TITLE = "\n\n## Forbidden Tools\n";


    private static final int MAX_DESC_LENGTH = 300;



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
        return assembleSections(renderSections(contextSpec, scope, skills, workspaceOptions, toolSpec));
    }

    /** Renders each non-empty dynamic category into its section body, keyed by {@link ContextSectionKind}. */
    @Builder(builderMethodName = "sectionsBuilder", builderClassName = "SectionsBuilder")
    public static Map<ContextSectionKind, String> renderSections(ContextSpec contextSpec, McpToolScope scope,
                                                                 List<SkillResume> skills,
                                                                 @Nullable WorkspaceOptions workspaceOptions,
                                                                 @Nullable ToolSpec toolSpec) {
        Map<ContextSectionKind, String> sections = new EnumMap<>(ContextSectionKind.class);
        putIfPresent(sections, ContextSectionKind.MCP, withMcpToolPrompt(scope));
        putIfPresent(sections, ContextSectionKind.SKILL, withSkillPrompt(skills));
        putIfPresent(sections, ContextSectionKind.MEMORY, withMemoryPrompt(contextSpec == null ? null : contextSpec.getMemory()));
        putIfPresent(sections, ContextSectionKind.PERMISSION, withPermissionPrompt(workspaceOptions));
        putIfPresent(sections, ContextSectionKind.ENVIRONMENT, withEnvironmentPrompt(workspaceOptions));
        putIfPresent(sections, ContextSectionKind.FORBIDDEN_TOOLS, withForbiddenToolsPrompt(toolSpec));
        return sections;
    }

    /**
     * Assembles the given section bodies in canonical {@link ContextSectionKind} order and closes the
     * block with {@link #CLOSE_LABEL}, or returns {@code null} if empty.
     */
    public static @Nullable UserMessageEntity assembleSections(Map<ContextSectionKind, String> bodies) {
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
            text.append(titleFor(kind));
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

    private static void putIfPresent(Map<ContextSectionKind, String> sections, ContextSectionKind kind,
                                     @Nullable String body) {
        if (body != null && !body.isBlank()) {
            sections.put(kind, body);
        }
    }

    private static String titleFor(ContextSectionKind kind) {
        return switch (kind) {
            case MCP -> MCP_TITLE;
            case SKILL -> SKILL_TITLE;
            case MEMORY -> MEMORY_TITLE;
            case PERMISSION -> PERMISSION_TITLE;
            case ENVIRONMENT -> ENVIRONMENT_TITLE;
            case FORBIDDEN_TOOLS -> FORBIDDEN_TOOLS_TITLE;
        };
    }

    private static @Nullable String withForbiddenToolsPrompt(@Nullable ToolSpec toolSpec) {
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

    /**
     * Renders the access mode together with what it means for this run.
     *
     * <p>The bare enum name used to be the whole section. A model that never saw a definition read the
     * identifier as advice and guessed the boundary: unsure whether a workspace-scoped tool could reach
     * a path outside, it either tried and got rejected, or routed around the tool with a shell command.
     * The meaning is written here, next to the value, so every application that sets an access mode
     * explains it the same way instead of each prompt inventing its own wording.</p>
     */
    private static @Nullable String withPermissionPrompt(@Nullable WorkspaceOptions options) {
        WorkspaceAccessMode mode = options == null ? null : options.getAccessMode();
        return mode == null ? null : "Access mode: " + mode.name() + "\n" + describeAccessMode(mode);
    }

    /**
     * Explains one access tier in terms the model can act on: what it may touch, and what to do when the
     * target lies beyond that.
     *
     * <p>The three tiers are the framework's own enum constants, not an application's permission menu, so
     * the wording stays about the filesystem boundary and never about approval flows an application may
     * layer on top.</p>
     */
    private static String describeAccessMode(WorkspaceAccessMode mode) {
        return switch (mode) {
            case READ_ONLY -> "Read-only: reading inside the workspace is allowed, every filesystem write "
                    + "is blocked, and tools that mutate files or run terminal commands are refused. "
                    + "Report what you would change instead of attempting a write.";
            case READ_WRITE -> "Read and write inside the workspace only: writes outside the workspace "
                    + "directory are blocked by the sandbox, and path-based file tools reject any path that "
                    + "resolves outside the workspace. Pass paths relative to the workspace root, and ask the "
                    + "user to widen the mode when the target really lies outside.";
            case FULL_FILESYSTEM_ACCESS -> "No path is fenced off: the sandbox applies no write restriction "
                    + "and path-based file tools accept absolute paths outside the workspace. Relative paths "
                    + "still resolve against the workspace root, so spell out an absolute path for a target "
                    + "elsewhere.";
        };
    }

    private static @Nullable String withEnvironmentPrompt(@Nullable WorkspaceOptions options) {
        return options == null ? null : EnvironmentFormatter.formatEntries(options.getEnvironment(), "");
    }

    private static String withSkillPrompt(List<SkillResume> skills) {
        if (skills == null || skills.isEmpty()) return null;
        StringBuilder stringBuilder = new StringBuilder();

        stringBuilder.append("If the user names a skill, or the task clearly matches a skill's description, call `read_skill` with that skill's exact entry path before taking any task action. ")
                .append("Load every applicable skill first, then follow its instructions in full. ")
                .append("The catalog below carries summaries only: never infer or act on a skill's instructions until you have loaded it. ")
                .append("If a skill's full text is already present in this conversation (for example, because the user invoked it directly), follow it and do not load it again. ")
                .append("Paths refer to the host-side Skill resources, independently of the execution workspace. ")
                .append("Read referenced files with the same tool, resolving references against the directory of the file that contains them.\n");

        for (SkillResume skill : skills) {
            stringBuilder.append("\n- ").append(skill.name()).append(": ").append(descriptionTruncate(skill.description()));
            if (skill.path() != null && !skill.path().isBlank()) {
                stringBuilder.append("\n  Entry path: ").append(skill.path());
            }
        }

        return stringBuilder.toString();
    }

    private static String withMemoryPrompt(List<String> memory) {
        if (memory == null || memory.isEmpty()) return null;
        List<String> bodies = memory.stream().filter(Objects::nonNull)
                .filter(body -> !body.isBlank()).toList();
        if (bodies.isEmpty()) return null;
        return String.join("\n", bodies);
    }

    private static String withMcpToolPrompt(@Nullable McpToolScope scope) {
        if (scope == null) {
            return null;
        }
        List<McpResume> mcps = scope.resumes();

        if (mcps.isEmpty()) {
            return null;
        }

        StringBuilder stringBuilder = new StringBuilder();

        stringBuilder.append("""
                Remote tools are hosted by MCP servers; the counts below are how many each one contributed.
                They are never declared as tools of their own and their parameter schemas are deliberately
                left out of this prompt: call `list_mcp_tools` with a server name to list that server's tools
                (name and description), or `search_tool` with `keyword` or `keywords` to get tool schemas directly,
                then call them through `call_mcp_tool`. A server holding more tools than one listing shows is
                listed in successive windows: pass `start` and `end` to read a later one, and keep going while
                the result reports `hasMore`.
                """);
        for (McpResume mcp : mcps) {
            stringBuilder.append("\n- ").append(mcp.name())
                    .append(" - ").append(descriptionOf(mcp))
                    .append(" - ").append(mcp.toolCount()).append(" tools");
        }
        return stringBuilder.toString();
    }



    /**
     * One server's declared description, or a placeholder when its configuration declares none.
     */
    private static String descriptionOf(McpResume mcp) {
        String description = descriptionTruncate(mcp.description());
        return description.isEmpty() ? "no description" : description;
    }

    /**
     * Normalizes whitespace first so leading/repeated blanks do not consume the length budget,
     * then truncates to {@link #MAX_DESC_LENGTH} without splitting a UTF-16 surrogate pair.
     */
    private static String descriptionTruncate(@Nullable String desc) {
        String normalized = normalize(desc);
        if (normalized.length() <= MAX_DESC_LENGTH) {
            return normalized;
        }
        int end = MAX_DESC_LENGTH;
        if (Character.isHighSurrogate(normalized.charAt(end - 1))) {
            end--;
        }
        return normalized.substring(0, end);
    }

    /**
     * Collapses a multi-line description to one line so a résumé entry cannot break the list.
     */
    private static String normalize(@Nullable String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

}
