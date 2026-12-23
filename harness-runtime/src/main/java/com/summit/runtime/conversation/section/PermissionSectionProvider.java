package com.summit.runtime.conversation.section;

import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;

/**
 * The access mode together with what it means for this run.
 *
 * <p>The bare enum name used to be the whole section. A model that never saw a definition read the
 * identifier as advice and guessed the boundary: unsure whether a workspace-scoped tool could reach
 * a path outside, it either tried and got rejected, or routed around the tool with a shell command.
 * The meaning is written here, next to the value, so every application that sets an access mode
 * explains it the same way instead of each prompt inventing its own wording.
 */
public final class PermissionSectionProvider implements ContextSectionProvider {

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.PERMISSION;
    }

    @Override
    public String heading() {
        return "## Workspace Permission";
    }

    @Override
    public String render(ContextSectionSources sources) {
        WorkspaceOptions options = sources.workspaceOptions();
        WorkspaceAccessMode mode = options == null ? null : options.getAccessMode();
        return mode == null ? null : "Access mode: " + mode.name() + "\n" + describeAccessMode(mode);
    }

    /**
     * Explains one access tier in terms the model can act on: what it may touch, and what to do when
     * the target lies beyond that.
     *
     * <p>The three tiers are the framework's own enum constants, not an application's permission
     * menu, so the wording stays about the filesystem boundary and never about approval flows an
     * application may layer on top.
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
}
