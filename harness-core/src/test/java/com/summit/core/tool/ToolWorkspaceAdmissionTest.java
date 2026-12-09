package com.summit.core.tool;

import com.summit.core.workspace.WorkspaceAccessMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工作区档位对工具准入的唯一判据：{@link ToolDefinition#executableUnderWorkspace(WorkspaceAccessMode)}。
 *
 * <p>执行期策略（{@code WorkspaceAccessToolPolicy}）与检索（{@code search_tool}）都问这一个问题，
 * 所以这里锁的是「只读档只挡写工具」这条边界本身：内核工具恒放行、声明只读的工具无事可挡、
 * 非只读档一律放行。判据一旦写反，模型会被展示一个执行时被拒的工具，或者被藏起一个能跑的工具。</p>
 */
class ToolWorkspaceAdmissionTest {

    @Test
    @DisplayName("READ_ONLY 只挡写工具：只读工具与内核工具照常放行")
    void readOnlyBlocksOnlyWritingTools() {
        assertFalse(writingTool("edit_file").executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "只读档必须挡住写工具");
        assertTrue(readOnlyTool("read_file").executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "声明只读的工具没有可挡的东西");
        assertTrue(kernelTool().executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "内核工具任何时候都能跑，档位不是应用能扣的东西");
    }

    @Test
    @DisplayName("其余档位（含未指定）一律放行写工具")
    void otherTiersAdmitEverything() {
        assertTrue(writingTool("edit_file").executableUnderWorkspace(WorkspaceAccessMode.READ_WRITE));
        assertTrue(writingTool("edit_file").executableUnderWorkspace(null),
                "没有工作区就没有只读约束，不能凭空造一条");
    }

    private static ToolDefinition<?> writingTool(String name) {
        return definition(name, ConcurrentPolicy.SERIAL_MUTATION);
    }

    private static ToolDefinition<?> readOnlyTool(String name) {
        return definition(name, ConcurrentPolicy.READ_ONLY);
    }

    /** 内核工具名 + 非只读并发策略：验证放行靠的是「内核」而不是「恰好只读」。 */
    private static ToolDefinition<?> kernelTool() {
        return definition(KernelTools.SEARCH, ConcurrentPolicy.SERIAL);
    }

    private static ToolDefinition<?> definition(String name, ConcurrentPolicy policy) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(policy)
                .executor(exec -> ToolExecuteResult.success("ok"))
                .build();
    }
}
