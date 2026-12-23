package com.summit.kernel.tools.gateway;

import com.summit.core.tool.KernelTools;
import com.summit.core.tool.ToolAccessScope;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolGateway;
import com.summit.core.tool.ToolRegistry;
import lombok.NonNull;

import java.util.function.Supplier;

/**
 * Answers a gateway call that the execution entry could not rewrite.
 *
 * <p>A resolvable gateway call never reaches this executor: it is rewritten into the call of the tool
 * it names before anything resolves it, so admission, concurrency, timeout, output truncation and
 * tool-call events all see that tool. Reaching here therefore means the call names nothing this run
 * may call — an unknown, forbidden, declared or recursive name, or a run that discloses nothing on
 * demand and has no MCP server — and the only useful answer is why, phrased so the model can correct
 * its next call.</p>
 */
public class CallToolExecutor implements ToolExecutor {

    /** Model-facing tool name; the lookup's {@code gateway} field refers to it. */
    public static final String NAME = KernelTools.CALL_TOOL;

    /** Resolved lazily: the registry holds this tool, so an eager reference would close a cycle. */
    private final Supplier<ToolRegistry> toolRegistry;

    public CallToolExecutor(Supplier<ToolRegistry> toolRegistry) {
        this.toolRegistry = toolRegistry;
    }

    @Override
    public @NonNull ToolExecuteResult execute(ToolExecution toolExecution) {
        ToolRegistry registry = toolRegistry == null ? null : toolRegistry.get();
        ToolAccessScope access = toolExecution.requireAccessScope();
        return switch (ToolGateway.resolve(
                toolExecution.getArgs(),
                access.requireMcpToolScope(),
                registry,
                access.toolSpec())) {
            case ToolGateway.Rejected rejected -> ToolExecuteResult.rejected(rejected.reason());
            // A caller outside the runtime hands the envelope here unforwarded; calling the named
            // tool is the runtime's job, not this executor's.
            case ToolGateway.Target target -> ToolExecuteResult.rejected(
                    ToolGateway.NAME + " cannot call '" + target.name() + "' on its own");
        };
    }
}
