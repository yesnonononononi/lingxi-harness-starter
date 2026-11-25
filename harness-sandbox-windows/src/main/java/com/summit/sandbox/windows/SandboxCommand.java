package com.summit.sandbox.windows;

import com.summit.core.runtime.ProcessCommand;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/**
 * One command to run inside the Windows restricted-token sandbox: the process to launch plus the
 * isolation policy that governs it.
 *
 * <p>This is the sandbox module's single command description. It pairs a
 * {@link ProcessCommand} — argv, working directory, deadline and output budget — with the two facts
 * only the sandbox knows: which workspace the process is allowed to touch and with which access
 * mode. {@link WindowsSandboxRunner} takes one of these instead of eight positional arguments.</p>
 *
 * @param workspaceRoot absolute workspace root the sandbox grants access to
 * @param mode          isolation profile: read-only or read-write access to the workspace
 * @param extraEnv      environment variables merged over the sandboxed defaults, never {@code null}
 * @param command       argv, working directory, deadline, charset and output budget to execute
 */
record SandboxCommand(Path workspaceRoot, SandboxMode mode, Map<String, String> extraEnv, ProcessCommand command) {

    SandboxCommand {
        Objects.requireNonNull(workspaceRoot, "workspaceRoot must not be null");
        Objects.requireNonNull(mode, "mode must not be null");
        Objects.requireNonNull(command, "command must not be null");
        extraEnv = extraEnv == null ? Map.of() : Map.copyOf(extraEnv);
    }
}
