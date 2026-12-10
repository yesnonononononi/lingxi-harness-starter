package com.summit.core.conversation.message;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every turn the runtime writes carries a marker; every turn without one is what the user said.
 *
 * <p>The judgement has to be one method because the history search for "the last thing the user
 * said" runs in three different components. When each site listed the markers it knew about, a new
 * runtime turn was read as a real question and summarized away — the user's actual question lost
 * behind the prompt the runtime added after it.</p>
 */
class UserMessageEntityMarkerTest {

    @Test
    void aTurnWithoutAMarkerIsWhatTheUserSaid() {
        UserMessageEntity plain = UserMessageEntity.from("hello");

        assertFalse(plain.runtimeAuthored());
        assertTrue(plain.authoredByUser());
    }

    @Test
    void everyRuntimeMarkerMakesTheTurnNotTheUsers() {
        assertTrue(UserMessageEntity.from("compaction").markPendingCompaction().runtimeAuthored());
        assertTrue(UserMessageEntity.from("context").markContextContract().runtimeAuthored());
        assertTrue(UserMessageEntity.from("images")
                .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE).runtimeAuthored());
    }

    @Test
    void aMarkerDoesNotBleedIntoTheSinglePurposeAccessors() {
        UserMessageEntity toolImage = UserMessageEntity.from("images")
                .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE);

        assertFalse(toolImage.hasCompactionMarker());
        assertFalse(toolImage.hasContextContract());
        assertFalse(toolImage.authoredByUser());
    }

    @Test
    void markersAccumulateInsteadOfReplacingEachOther() {
        UserMessageEntity marked = UserMessageEntity.from("both")
                .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE)
                .markContextContract();

        assertTrue(marked.runtimeAuthored());
        assertTrue(marked.hasContextContract());
    }

    /** Closing the judgement must not change what compaction may remove. */
    @Test
    void retainForCompactionStillOnlyReactsToTheCompactionMarker() {
        UserMessageEntity compaction = UserMessageEntity.from("compaction").markPendingCompaction();
        assertSame(compaction, compaction.retainForCompaction(false));

        UserMessageEntity removable = compaction.retainForCompaction(true);
        assertEquals(Boolean.TRUE, removable.getAttrs().get(UserMessageEntity.COMPACT));
        assertNull(removable.retainForCompaction(true));

        UserMessageEntity toolImage = UserMessageEntity.from("images")
                .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE);
        assertSame(toolImage, toolImage.retainForCompaction(true));
    }

    /**
     * A bean-style name would be written into every stored execution: the snapshot mapper treats
     * {@code get}/{@code is} accessors as properties, and an older reader rejects the unknown field.
     */
    @Test
    void theJudgementIsNotSerializedAsAProperty() throws Exception {
        String json = com.summit.core.json.ExecutionJson.newObjectMapper()
                .writeValueAsString(UserMessageEntity.from("hi"));

        assertFalse(json.contains("authoredByUser"), json);
        assertFalse(json.contains("runtimeAuthored"), json);
    }
}
