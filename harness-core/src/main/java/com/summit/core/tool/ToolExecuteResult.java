package com.summit.core.tool;


import com.fasterxml.jackson.annotation.JsonIgnore;
import com.summit.core.conversation.event.AgentEvent;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.ToString;

import java.util.List;
import java.util.Map;
import java.util.Objects;


@Builder
@Data
public class ToolExecuteResult {

    /** Fallback name when no tool definition is available, so bookkeeping always has a bucket. */
    public static final String UNKNOWN_TOOL_NAME = "unknown tool";

    /** Framework-level outcome: {@code 1} = the framework ran the tool, {@code 0} = it failed. */
    private Integer code;

    /**
     * The tool's own exit status, when it has one (e.g. a shell command's {@code $?}), or
     * {@code null} when the tool has no such notion.
     *
     * <p>Deliberately separate from {@link #code}: {@code code} answers "did the framework execute
     * the tool", while a process exit status answers "what did the tool report", and the two invert
     * — a shell exit status of {@code 0} means success while {@link #isSuccess()} is true only for
     * {@code code == 1}. Folding them together would flip every successful command to failed.</p>
     */
    private Integer exitCode;


    private String id;

    // tool request index
    private int requestIndex;

    private ToolDefinition<?> toolSpecification;

    private ToolResultType toolResultType;

    private String toolOutput;

    /** Whether {@link #toolOutput} was truncated to fit the tool's output budget. */
    private boolean outputTruncated;

    private ToolCallStatus status;

    /**
     * The tool that actually ran, used to group results per tool.
     *
     * <p>Deliberately not {@link #id}: {@code id} identifies <b>one call</b>, so the same tool called
     * twice has two ids and grouping by it would open a new bucket every time. A call that went
     * through a gateway records the resolved target tool name, so switching the target lands in a
     * different bucket. A call naming a tool that does not exist keeps the name the model wrote, so
     * inventing different tool names is not counted as one tool failing repeatedly.</p>
     */
    private String toolName;

    /**
     * the field allows the user to carry some extra information to the {@link AgentEvent}
     */
    private Map<String, Object> toolMetaData;

    /**
     * Images the tool produced for the model to see.
     *
     * <p>The runtime injects them as one user turn after the tool batch commits, because a tool
     * message cannot carry pixels on any provider. A result without images is the common case and
     * stays untouched.
     *
     * <p>Deliberately outside {@link #toolMetaData}: that map is published through
     * {@code ToolCallEndEvent} and rendered into logs, where a base64 payload would flood both. The
     * same reason keeps it out of {@link #toString()} and out of every JSON rendering of this
     * class.</p>
     */
    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    @JsonIgnore
    private List<ToolImage> images;

    /**
     * Attaches the images this result carries. Executors build the text result first and attach the
     * payload afterwards, so no existing {@code success} overload had to grow another parameter.
     */
    public ToolExecuteResult withImages(List<ToolImage> images) {
        this.images = images == null || images.isEmpty() ? null : List.copyOf(images);
        return this;
    }

    /**
     * The images this result carries, never {@code null}.
     *
     * <p>The only accessor: every consumer — the injection step, the transcript writer, tests —
     * asks here, so "no images" is spelled once instead of as a null check at each call site.</p>
     */
    public List<ToolImage> getImages() {
        return images == null ? List.of() : List.copyOf(images);
    }

    /** Whether this result carries any image for the model. */
    public boolean hasImages() {
        return images != null && !images.isEmpty();
    }

    public static ToolExecuteResult success(String toolOutput) {
        return ToolExecuteResult.builder()
                .code(1)
                .toolResultType(ToolResultType.NORMAL)
                .toolOutput(Objects.requireNonNullElse(toolOutput, ""))
                .build();
    }

    public static ToolExecuteResult success(String output, ToolResultType toolResultType, Map<String, Object> toolMetaData) {
        return ToolExecuteResult.builder()
                .code(1)
                .toolResultType(toolResultType)
                .toolOutput(Objects.requireNonNullElse(output, ""))
                .toolMetaData(toolMetaData)
                .build();
    }


    public static ToolExecuteResult success(String toolOutput, ToolResultType toolResultType) {
        return ToolExecuteResult.builder()
                .code(1)
                .toolResultType(toolResultType)
                .toolOutput(Objects.requireNonNullElse(toolOutput, ""))
                .build();
    }


    /**
     * Returns a successful placeholder result that asks the loop to commit this tool round and
     * suspend. No thread or future is retained by the framework.
     */
    public static ToolExecuteResult promise(String toolOutput) {
        return success(toolOutput, ToolResultType.PROMISE);
    }

    public static ToolExecuteResult promise(String toolOutput, Map<String, Object> toolMetaData) {
        return success(toolOutput, ToolResultType.PROMISE, toolMetaData);
    }

    /**
     * Returns a successful result that asks the loop to commit this tool round and complete the
     * execution instead of starting another model round.
     */
    public static ToolExecuteResult finish(String toolOutput) {
        return success(toolOutput, ToolResultType.FINISH);
    }

    public static ToolExecuteResult err(String toolOutput) {
        return err(toolOutput, ToolResultType.NORMAL, null);
    }


    public static ToolExecuteResult err(String toolOutput, ToolResultType toolResultType) {
        return err(toolOutput, toolResultType, null);
    }

    public static ToolExecuteResult err(String toolOutput, ToolResultType toolResultType, Map<String, Object> toolMetaData) {
        return ToolExecuteResult.builder()
                .code(0)
                .toolResultType(toolResultType)
                .toolMetaData(toolMetaData)
                .toolOutput(Objects.requireNonNullElse(toolOutput, ""))
                .build();
    }



    /** 构造显式被拒绝的结果（如网关/策略拦截），保留 {@link ToolCallStatus#REJECTED} 语义。 */
    public static ToolExecuteResult rejected(String toolOutput) {
        return ToolExecuteResult.builder()
                .code(0)
                .toolResultType(ToolResultType.NORMAL)
                .status(ToolCallStatus.REJECTED)
                .toolOutput(Objects.requireNonNullElse(toolOutput, ""))
                .build();
    }

    /** 解析最终状态：已显式声明的状态优先（如 REJECTED / TIMED_OUT / CANCELLED），其次按 promise / success 推导，最后回落默认失败态。 */
    public ToolCallStatus resolveStatus(ToolCallStatus defaultFailureStatus) {
        if (this.status != null) {
            return this.status;
        }
        if (isPromise()) {
            return ToolCallStatus.PROMISED;
        }
        return isSuccess() ? ToolCallStatus.COMPLETED : defaultFailureStatus;
    }

    /**
     * The name to group and display this result by: the recorded tool name when there is one, the
     * definition's name otherwise, and {@link #UNKNOWN_TOOL_NAME} as the last resort.
     *
     * <p>The single place this question is answered: failure bookkeeping and the tool message
     * conversion both ask here, so a result is grouped by the same key everywhere.</p>
     */
    public String effectiveToolName() {
        if (this.toolName != null && !this.toolName.isBlank()) return this.toolName;
        return this.toolSpecification == null ? UNKNOWN_TOOL_NAME : this.toolSpecification.name();
    }

    public boolean isSuccess() {
        return Integer.valueOf(1).equals(this.code);
    }

    public boolean isPromise() {
        return this.toolResultType == ToolResultType.PROMISE;
    }

    public boolean isFinish() {
        return this.toolResultType == ToolResultType.FINISH;
    }
}
