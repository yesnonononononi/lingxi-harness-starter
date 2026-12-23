package com.summit.runtime.conversation.section;

import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.skill.SkillResume;
import com.summit.core.tool.ToolRegistry;
import com.summit.core.workspace.WorkspaceOptions;

import java.util.List;

/**
 * Everything a dynamic-context section may render from, handed over as one value.
 *
 * <p>A section provider reads only what it needs out of this snapshot. Bundling the sources keeps
 * the provider signature stable: a new source is one more component here, not one more parameter
 * threaded through every provider that does not use it.
 *
 * @param contextSpec      the request's context spec; {@code null} when a caller built a block by hand
 * @param scope            remote tools in force this round; never {@code null}
 * @param skills           the skill catalog; never {@code null}
 * @param workspaceOptions access mode and environment; {@code null} when the run has no workspace
 * @param toolSpec         tool visibility, including the forbidden and deferred lists; {@code null}
 *                         when absent
 * @param toolRegistry     the process-wide static tools; {@code null} when the caller has none, in
 *                         which case a section that wants a tool's description prints the name alone
 */
public record ContextSectionSources(ContextSpec contextSpec,
                                    McpToolScope scope,
                                    List<SkillResume> skills,
                                    WorkspaceOptions workspaceOptions,
                                    ToolSpec toolSpec,
                                    ToolRegistry toolRegistry) {

    public ContextSectionSources {
        scope = scope == null ? McpToolScope.EMPTY : scope;
        skills = skills == null ? List.of() : List.copyOf(skills);
    }
}
