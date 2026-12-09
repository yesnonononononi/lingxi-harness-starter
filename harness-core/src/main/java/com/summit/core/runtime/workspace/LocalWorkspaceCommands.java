package com.summit.core.runtime.workspace;

import com.summit.core.runtime.CommandHandler;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.ProcessRunner;
import com.summit.core.runtime.RuntimeEnvironment;

import java.io.IOException;
import java.util.Objects;

/**
 * {@link WorkspaceCommands} for a workspace that runs commands directly on the host.
 *
 * <p>Shell choice comes from {@link RuntimeEnvironment}: the requested shell when the caller named
 * one, the environment default otherwise. Transport and limits are the shared
 * {@link ProcessRunner} contract, so a local command behaves exactly like any other host process.</p>
 */
public final class LocalWorkspaceCommands implements WorkspaceCommands {

    private final RuntimeEnvironment environment;

    /**
     * @param environment runtime environment whose shell and executable location build the argv
     */
    public LocalWorkspaceCommands(RuntimeEnvironment environment) {
        this.environment = Objects.requireNonNull(environment, "workspace environment");
        Objects.requireNonNull(environment.shellType(), "workspace shellType must not be null");
    }

    @Override
    public CommandResult execute(CommandRequest request) throws IOException, InterruptedException {
        return ProcessRunner.run(toProcessCommand(request));
    }

    @Override
    public CommandHandler startCommand(CommandRequest request) throws IOException {
        return ProcessRunner.start(toProcessCommand(request));
    }
    private ProcessCommand toProcessCommand(CommandRequest request) {
        Objects.requireNonNull(request, "command request must not be null");
        return request.toProcessCommand(environment.buildCommand(request.shell(), request.command()));
    }
}
