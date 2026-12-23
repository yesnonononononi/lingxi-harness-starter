package com.summit.runtime.conversation;

import com.summit.core.agent.AgentRequest;
import com.summit.core.conversation.ChangedDiff;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.skill.SkillResume;
import com.summit.runtime.conversation.section.ContextSectionRegistry;
import com.summit.runtime.conversation.section.ContextSectionSources;
import lombok.NonNull;

import java.util.*;

/**
 * Decides where this round's dynamic context belongs.
 *
 * <p>The decision is read from the execution's own messages — not from
 * {@code request.contextSpec.context}, which is only the snapshot the application handed in and
 * never sees the messages the framework appended. Reading the wrong list made every round look
 * like "no dynamic context yet".</p>
 *
 * <p>A change is never answered by rewriting history. Messages that already went to the provider
 * are immutable as far as the cache is concerned: replacing one in the middle invalidates every
 * token after it. So a changed context is <b>inserted</b>, right before this round's user turn and
 * never after it — a background block behind the user turn splits the model's attention away from
 * what was actually asked.</p>
 */
public final class ContextChangeDiscover {

    private ContextChangeDiscover() {
    }



    /**
     * The placement of this round's dynamic context.
     *
     * <p>{@code insert == false} means history stays exactly as it is, which is the common case and
     * the one worth optimising for: an unchanged context costs no token, no cache miss and no
     * allocation.</p>
     */
    public record Layout(boolean insert,
                         int insertIndex,
                         UserMessageEntity newContext,
                         @NonNull Map<ContextSectionKind, ChangedDiff> changedKindByLocation
    ) {

        static Layout unchanged(int insertIndex) {
            return new Layout(false, insertIndex,null, Map.of());
        }
    }

    /**
     * Computes the placement without touching the list it is given.
     *
     * @param messages the execution's current messages, in send order
     * @param registry the sections this run renders; their bodies are what gets compared per kind
     */
    public static Layout layout(List<Message> messages, AgentRequest request, McpToolScope scope,
                                List<SkillResume> skills, ContextSectionRegistry registry) {

        int insertIndex = insertIndexOf(messages);

        Map<ContextSectionKind, String> desired = ContextDynamicAssembler.renderSections(
                new ContextSectionSources(request.getContextSpec(), scope, skills,
                        request.getWorkspaceOptions(), request.getToolSpec()), registry);

        Map<ContextSectionKind, String> baseline = ContextDynamicAssembler.latestSections(messages, insertIndex);
        Map<ContextSectionKind, ChangedDiff> changedKindByLocation = new HashMap<>();

        Map<ContextSectionKind, String> changed = new EnumMap<>(ContextSectionKind.class);

        for (ContextSectionKind kind : ContextSectionKind.values()) {

            String current = desired.get(kind);

            String previous = baseline.get(kind);

            String effectivePrevious = ContextDynamicAssembler.CLEARED_BODY.equals(previous) ? null : previous;

            if (!Objects.equals(current, effectivePrevious)) {
                String newContent = Objects.requireNonNullElse(current, ContextDynamicAssembler.CLEARED_BODY);
                changed.put(kind, newContent);
                changedKindByLocation.put(kind, new ChangedDiff(effectivePrevious, newContent));
            }
        }

        if (changed.isEmpty()) {
            return Layout.unchanged(insertIndex);
        }
        return new Layout(true, insertIndex, ContextDynamicAssembler.assembleSections(changed, registry),changedKindByLocation);
    }

    /**
     * The index this round's user turn currently occupies.
     *
     * <p>Existing dynamic-context messages are skipped, so a retried round does not stack a new
     * block in front of the previous one.</p>
     */
    private static int insertIndexOf(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessageEntity user && user.authoredByUser()) {
                return i;
            }
        }
        return messages.size();
    }
}
