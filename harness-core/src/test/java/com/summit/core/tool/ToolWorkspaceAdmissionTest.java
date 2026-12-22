package com.summit.core.tool;

import com.summit.core.workspace.WorkspaceAccessMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工作区档位对工具准入的唯一判据：{@link ToolDefinition#executableUnderWorkspace(WorkspaceAccessMode)}。
 *
 * <p>执行期拦截器（{@code WorkspaceAccessInterceptor}）与检索（{@code search_tool}）都问这一个问题，
 * 所以这里锁的是「只读档只挡有副作用工具」这条边界本身：内核工具恒放行、声明 {@code hasSideEffects = false}
 * 的工具无事可挡（不论并发策略是 {@code SERIAL} 还是 {@code CONCURRENT}）、非只读档一律放行。</p>
 */
class ToolWorkspaceAdmissionTest {

    @Test
    @DisplayName("READ_ONLY 只挡有副作用的工具：无副作用工具（含串行）与内核工具照常放行")
    void readOnlyBlocksOnlyToolsWithSideEffects() {
        assertFalse(definition("edit_file", ConcurrentPolicy.SERIAL, true)
                        .executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "只读档必须挡住串行写工具");
        assertFalse(definition("isolated_write", ConcurrentPolicy.CONCURRENT, true)
                        .executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "只读档必须挡住允许并发但有副作用的工具");
        assertTrue(definition("read_file", ConcurrentPolicy.CONCURRENT, false)
                        .executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "并发只读工具没有可挡的东西");
        assertTrue(definition("require_choice", ConcurrentPolicy.SERIAL, false)
                        .executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "串行无副作用工具（如交互等待）在只读档也必须放行");
        assertTrue(definition(KernelTools.SEARCH, ConcurrentPolicy.SERIAL, true)
                        .executableUnderWorkspace(WorkspaceAccessMode.READ_ONLY),
                "内核工具任何时候都能跑，档位不是应用能扣的东西");
    }

    @Test
    @DisplayName("其余档位（含未指定）一律放行有副作用的工具")
    void otherTiersAdmitEverything() {
        ToolDefinition<?> writingTool = definition("edit_file", ConcurrentPolicy.SERIAL, true);
        assertTrue(writingTool.executableUnderWorkspace(WorkspaceAccessMode.READ_WRITE));
        assertTrue(writingTool.executableUnderWorkspace(null),
                "没有工作区就没有只读约束，不能凭空造一条");
    }

    private static ToolDefinition<?> definition(String name, ConcurrentPolicy policy, boolean hasSideEffects) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(policy)
                .hasSideEffects(hasSideEffects)
                .executor(exec -> ToolExecuteResult.success("ok"))
                .build();
    }
}
