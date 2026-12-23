package com.summit.runtime.conversation.section;

import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.prompt.EnvironmentFormatter;
import com.summit.core.workspace.WorkspaceOptions;

/**
 * The execution environment entries of the workspace (operating system, shell, directories).
 *
 * <p>A run without a workspace has nothing to describe and contributes no section.
 */
public final class EnvironmentSectionProvider implements ContextSectionProvider {

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.ENVIRONMENT;
    }

    @Override
    public String heading() {
        return "## Workspace Environment";
    }

    @Override
    public String render(ContextSectionSources sources) {
        WorkspaceOptions options = sources.workspaceOptions();
        return options == null ? null : EnvironmentFormatter.formatEntries(options.getEnvironment(), "");
    }
}
