package com.summit.sandbox.windows;

import com.summit.core.runtime.CommandHandler;
import com.summit.core.runtime.ProcessCoordinator;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.workspace.CommandRequest;
import com.summit.core.runtime.workspace.ShellType;
import com.summit.core.runtime.workspace.WorkspaceCommands;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@link WorkspaceCommands} adapter that runs every command through {@link WindowsSandboxRunner}.
 *
 * <p>The adapter owns the two decisions the sandbox cannot make for the caller: which shell turns the
 * raw command text into argv, and which working directory the command runs in. Both are resolved
 * here, once, so the sandbox always receives a fully specified {@link SandboxCommand}.</p>
 *
 * <p>Requested shells are used as requested — the sandbox never substitutes another interpreter. A
 * {@code null} shell keeps this workspace's default, {@code cmd.exe}, because the sandboxed
 * environment exposes only the {@code System32} toolchain.</p>
 */
final class WindowsWorkspaceCommands implements WorkspaceCommands {

    private final Path workspaceRoot;
    private final SandboxMode mode;
    private final Map<String, String> environment;

    /**
     * @param workspaceRoot workspace the sandbox grants access to
     * @param mode          isolation profile applied to every command
     * @param environment   extra environment variables visible to every command
     */
    WindowsWorkspaceCommands(Path workspaceRoot, SandboxMode mode, Map<String, String> environment) {
        this.workspaceRoot = Objects.requireNonNull(workspaceRoot, "workspaceRoot").toAbsolutePath().normalize();
        this.mode = Objects.requireNonNull(mode, "mode");
        this.environment = Map.copyOf(Objects.requireNonNull(environment, "environment"));
    }

    @Override
    public CommandHandler startCommand(CommandRequest request) throws IOException {
        Objects.requireNonNull(request, "command request must not be null");
        ShellType shell = request.shell() == null ? ShellType.CMD : request.shell();
        List<String> argv = shell.buildCommand(request.command());
        CommandRequest resolved = request.withWorkDir(resolveWorkDir(request.workDir()).toString());
        ProcessCommand processCommand = resolved.toProcessCommand(argv);
        return WindowsSandboxRunner.start(new SandboxCommand(workspaceRoot, mode, environment, processCommand));
    }

    @Override
    public CommandResult execute(CommandRequest request) throws IOException, InterruptedException {
        return ProcessCoordinator.waitFor(startCommand(request));
    }

    /**
     * Resolves the requested working directory and requires it to stay inside the workspace.
     *
     * @param workDir caller-supplied directory, absolute or relative to the workspace root;
     *                {@code null} or blank means the workspace root
     * @return the normalized directory the command runs in
     * @throws IllegalArgumentException when the directory escapes the workspace root
     */
    private Path resolveWorkDir(String workDir) {
        if (workDir == null || workDir.isBlank()) {
            return workspaceRoot;
        }
        Path candidate = Path.of(workDir);
        Path normalized = (candidate.isAbsolute() ? candidate : workspaceRoot.resolve(candidate))
                .toAbsolutePath()
                .normalize();
        if (!normalized.startsWith(workspaceRoot)) {
            throw new IllegalArgumentException("Working directory escapes workspace root: " + workDir);
        }
        return normalized;
    }
}
