package com.summit.runtime.conversation.section;

import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ContextWindow;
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
 * @param budget           the token ceiling a budgeted section may spend; never {@code null}. A
 *                         caller that states none gets the window its request carries, which is the
 *                         right ceiling for a block rendered outside a running execution
 */
public record ContextSectionSources(ContextSpec contextSpec,
                                    McpToolScope scope,
                                    List<SkillResume> skills,
                                    WorkspaceOptions workspaceOptions,
                                    ToolSpec toolSpec,
                                    ToolRegistry toolRegistry,
                                    SectionTokenBudget budget) {

    public ContextSectionSources {
        scope = scope == null ? McpToolScope.EMPTY : scope;
        skills = skills == null ? List.of() : List.copyOf(skills);
        budget = budget == null ? budgetOf(contextSpec) : budget;
    }

    /** The six-component form: the window the request states decides the budget. */
    public ContextSectionSources(ContextSpec contextSpec,
                                 McpToolScope scope,
                                 List<SkillResume> skills,
                                 WorkspaceOptions workspaceOptions,
                                 ToolSpec toolSpec,
                                 ToolRegistry toolRegistry) {
        this(contextSpec, scope, skills, workspaceOptions, toolSpec, toolRegistry, null);
    }

    /** The budget an execution that stated none gets: the window of the request it renders for. */
    private static SectionTokenBudget budgetOf(ContextSpec contextSpec) {
        int window = contextSpec == null
                ? ContextWindow.DEFAULT.inputTokens() : contextSpec.effectiveContextWindow().inputTokens();
        return new SectionTokenBudget(window, null);
    }
}
