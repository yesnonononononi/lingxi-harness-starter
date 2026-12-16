package com.summit.runtime.prompt;

import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.prompt.PromptAssembler;
import com.summit.core.runtime.RuntimeEnvironment;
import com.summit.core.runtime.workspace.Workspace;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

/**
 * Assembles the stable leading system message of one execution: where the agent runs, the
 * framework's note on ending a run, and the prompt the application wrote.
 *
 * <p>Nothing that changes between rounds belongs here. Remote-tool résumés, skills, memory and the
 * task manifest are rendered by {@code ContextDynamicAssembler} and travel as a user message, so
 * this text stays constant and the provider can serve the prompt-cache prefix it already holds.</p>
 *
 * <p>Sections are appended in the order the caller chains them, and a section whose input is empty
 * is skipped outright: a heading with nothing under it costs tokens and tells the model nothing.</p>
 */
public class SystemPromptAssembler implements PromptAssembler {
    @Getter
    private String systemPrompt;

    private final StringBuilder stringBuilder = new StringBuilder();

    /**
     * The framework's operating note on the one entry that ends a run, and the batch condition that
     * entry has to meet. Constant text like the environment section above it, so it costs the prompt
     * cache nothing and never moves between rounds.
     */
    private static final String EXECUTION_FINISH_SECTION = "\n\n## Execution finish"
            + "\nCall `execution_finish` once the task is complete and nothing remains to be done: the run"
            + " stops after this round is recorded and no further model round runs."
            + " It must be the only tool call in its round — a round that also carries another tool call, or"
            + " calls `execution_finish` more than once, has its `execution_finish` call rejected. Keep"
            + " calling other tools while work is still pending.";

    /**
     * Starts a fresh assembly over the given workspace.
     *
     * <p>Returns a new assembler rather than mutating this one, so a builder can be reused for
     * another execution without inheriting the previous one's sections. Every append below targets
     * the instance being returned — writing to {@code this} and handing back a different, empty
     * object is how the execution-environment section silently disappeared from every prompt.</p>
     *
     * <p>The working directory is stated here because it is resolved once per execution and cannot
     * move afterwards: a model that is not told where it runs resolves relative paths against
     * whatever its tools happen to default to, and writes into someone else's repository. It is not
     * re-rendered per round — nothing switches workspaces mid-execution.</p>
     */
    @Override
    public PromptAssembler startWithWorkspace(Workspace workspace) {
        SystemPromptAssembler started = new SystemPromptAssembler();
        if (workspace != null) {
            RuntimeEnvironment environment = workspace.runtimeEnvironment();
            started.stringBuilder.append("\n\n## Execution environment")
                    .append("\n- Commands run in the assigned workspace environment, not necessarily on the host machine.")
                    .append("\n- Workspace root: ").append(workspace.workDir())
                    .append("\n- Reported OS: ").append(text(environment == null ? null : environment.osType()))
                    .append("; shell: ").append(text(environment == null ? null : environment.shellType()))
                    .append("; charset: ").append(text(environment == null ? null : environment.charset())).append('.');

            if (environment != null) {
                started.stringBuilder.append(environment.isolated()
                        ? "\n- This workspace is isolated; host tools and files are available only when explicitly exposed."
                        : "\n- This workspace is not isolated; host tools and files are reachable.");
            }
        }

        // Not environment information: how a run ends holds for every execution, so it is appended
        // whether or not a workspace was resolved.
        started.stringBuilder.append(EXECUTION_FINISH_SECTION);
        return started;
    }

    @Override
    public PromptAssembler withBusinessPrompt(String businessPrompt) {
        if (isBlank(businessPrompt)) {
            return this;
        }
        stringBuilder.append("\n\n## Business Prompt\n").append(businessPrompt.strip());
        return this;
    }

    /**
     * Returns the assembled prompt, without the blank lines the section separators leave at either
     * end. Every section opens with {@code \n\n} so that sections never run together; the first and
     * last ones have nothing to be separated from.
     */
    @Override
    public SystemMessageEntity complete() {
        this.systemPrompt = this.stringBuilder.toString().strip();
        this.stringBuilder.setLength(0);

        return SystemMessageEntity.builder()
                .text(this.systemPrompt)
                .build();
    }

    private static boolean isBlank(@Nullable String text) {
        return text == null || text.isBlank();
    }

    private static String text(@Nullable Object value) {
        return value == null ? "unknown" : value.toString();
    }
}
