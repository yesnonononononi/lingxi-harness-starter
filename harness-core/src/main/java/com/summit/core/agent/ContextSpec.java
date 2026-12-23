package com.summit.core.agent;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.summit.core.conversation.message.Message;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.jackson.Jacksonized;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@Jacksonized
@NoArgsConstructor
@AllArgsConstructor
public class ContextSpec {
    private String systemPrompt;
    @Builder.Default
    private List<Message> context = new ArrayList<>();
    /** Optional memory bodies appended to the system prompt, in list order. */
    @Builder.Default
    private List<String> memory = List.of();

    /**
     * Optional skill full texts the application preloaded for this run, in list order.
     *
     * <p>Same shape as {@link #memory}: ready-to-read bodies, never a snapshot of anything. They
     * land in the {@code SKILL_BODY} section, so a changed skill text is a changed section and pays
     * for a new block instead of invalidating the leading system prompt.</p>
     */
    @Builder.Default
    private List<String> skillBodies = List.of();

    /**
     * Context window of this execution, or {@code null} for the framework default of
     * {@link ContextWindow#DEFAULT}.
     *
     * <p>Volatile because the window is the one part of the request an application may revise while
     * the run is in flight: the loop re-reads it at every checkpoint, so a write from another thread
     * has to be visible to that read.</p>
     */
    private volatile ContextWindow contextWindow;

    /** Inline image window of this execution, or {@code null} for {@link ImageWindow#DEFAULT}. */
    private volatile ImageWindow imageWindow;

    /** The context window in force, never {@code null}. */
    @JsonIgnore
    public ContextWindow effectiveContextWindow() {
        ContextWindow window = this.contextWindow;
        return window == null ? ContextWindow.DEFAULT : window;
    }

    /** The inline image window in force, never {@code null}. */
    @JsonIgnore
    public ImageWindow effectiveImageWindow() {
        ImageWindow window = this.imageWindow;
        return window == null ? ImageWindow.DEFAULT : window;
    }
}
