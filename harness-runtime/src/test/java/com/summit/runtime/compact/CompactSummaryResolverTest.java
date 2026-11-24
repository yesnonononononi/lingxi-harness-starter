package com.summit.runtime.compact;

import com.summit.core.conversation.ConversationManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import com.summit.core.conversation.event.ContextEventPublisher;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

class CompactSummaryResolverTest {

    @Test
    void resolvesAWellFormedSummaryObject() {
        String raw = """
                {
                  "goal": "Implement model configuration CRUD",
                  "summary": "Backend commands consolidated",
                  "completed": ["task-1", "task-2"],
                  "pending": ["task-3"],
                  "state": "DONE"
                }
                """;

        ContextSummary summary = CompactSummaryResolver.resolve(raw);

        assertNotNull(summary);
        assertEquals("Implement model configuration CRUD", summary.getGoal());
        assertEquals("Backend commands consolidated", summary.getSummary());
        assertEquals(List.of("task-1", "task-2"), summary.getCompleted());
        assertEquals(List.of("task-3"), summary.getPending());
        assertEquals("DONE", summary.getState());
    }

    /**
     * A summary that was cut in half (the tool output cap) has to be salvaged, and the legacy
     * {@code completed[]} / {@code pending[]} aliases must not break the salvage: they used to be
     * interpolated into a regex verbatim, throwing {@code PatternSyntaxException}, which turned the
     * whole summary into {@code null} and left the agent loop compacting over and over again.
     */
    @Test
    void salvageOfATruncatedOutputNeverFails() {
        String truncated = "{\"goal\": \"Implement model configuration CRUD\", \"summary\": \"Backend commands consolidated\", "
                + "\"completed[]\": [\"task-1\", \"task-2\"], \"pending[]\": [\"task-";

        ContextSummary summary = CompactSummaryResolver.resolve(truncated);

        assertNotNull(summary);
        assertEquals("Implement model configuration CRUD", summary.getGoal());
        assertEquals("Backend commands consolidated", summary.getSummary());
        assertEquals(List.of("task-1", "task-2"), summary.getCompleted());
    }

    @Test
    void typographicQuotesInsideAValueDoNotBreakTheJson() {
        String raw = "{\"goal\": \"g\", \"summary\": \"Added the \u201cAdd a custom model\u201d entry\", \"state\": \"DONE\"}";

        ContextSummary summary = CompactSummaryResolver.resolve(raw);

        assertNotNull(summary);
        assertEquals("Added the \u201cAdd a custom model\u201d entry", summary.getSummary());
    }

    @Test
    void proseWithoutAnyJsonFallsBackToTheRawText() {
        ContextSummary summary = CompactSummaryResolver.resolve("A plain-text summary without structured fields");

        assertNotNull(summary);
        assertEquals("A plain-text summary without structured fields", summary.getSummary());
    }

    /**
     * A compact model that answers the transcript instead of summarizing it must not become the
     * summary: the rebuilt session would carry only that sentence and lose the whole history.
     */
    @Test
    void agentActionsAreRejectedInsteadOfUsedAsTheSummary() {
        String output = """
                I'll investigate the bookmark blank-page bug. First let me check the current state of the page-preview code.
                <tool_call>
                <invoke name="execute_command">{"command":"dir"}</invoke>
                """;

        assertNull(CompactSummaryResolver.resolve(output));
    }

    @Test
    void blankOutputResolvesToNull() {
        assertNull(CompactSummaryResolver.resolve(null));
        assertNull(CompactSummaryResolver.resolve("   "));
    }

    /**
     * The rebuild contract takes text, so a session can be rebuilt from any summary source. These
     * cover the two ends of that contract: a blank output must leave the context alone rather than
     * rebuild it from nothing, and a usable one must reach the manager already rendered.
     */
    @Test
    void blankOutputLeavesTheContextUntouched() {
        List<String> rebuilt = new ArrayList<>();
        ConversationManager manager = stubManager(rebuilt);

        assertFalse(new DefaultCompactSummaryApplier(manager, CheckpointSaver.NONE).apply("   ", null));
        assertTrue(rebuilt.isEmpty());
    }

    @Test
    void aUsableSummaryReachesTheManagerAsRenderedText() {
        List<String> rebuilt = new ArrayList<>();
        ConversationManager manager = stubManager(rebuilt);
        String raw = "{\"goal\":\"g\",\"summary\":\"s\",\"completed\":[\"c\"],\"pending\":[],\"state\":\"DONE\"}";

        assertTrue(new DefaultCompactSummaryApplier(manager, CheckpointSaver.NONE).apply(raw, null));
        assertEquals(1, rebuilt.size());
        assertTrue(rebuilt.getFirst().contains("summary:\ns"), rebuilt.getFirst());
        assertTrue(rebuilt.getFirst().contains("overturned:\n[]"), rebuilt.getFirst());
        assertTrue(rebuilt.getFirst().contains("unresolved:\n[]"), rebuilt.getFirst());
        assertTrue(rebuilt.getFirst().contains("completed task:\n[c]"), rebuilt.getFirst());
    }

    @Test
    void overturnedAndUnresolvedFieldsAreParsedAndRendered() {
        String raw = """
                {
                  "goal": "g",
                  "summary": "s",
                  "overturned": ["ContextPrefixChangedEvent was merged into ContextChangedEvent"],
                  "unresolved": ["verify downstream listener"],
                  "completed": ["c"],
                  "pending": [],
                  "state": "DONE"
                }
                """;
        ContextSummary parsed = CompactSummaryResolver.resolve(raw);
        assertNotNull(parsed);
        assertEquals(List.of("ContextPrefixChangedEvent was merged into ContextChangedEvent"), parsed.getOverturned());
        assertEquals(List.of("verify downstream listener"), parsed.getUnresolved());

        List<String> rebuilt = new ArrayList<>();
        ConversationManager manager = stubManager(rebuilt);
        assertTrue(new DefaultCompactSummaryApplier(manager, CheckpointSaver.NONE).apply(raw, null));
        assertTrue(rebuilt.getFirst().contains("overturned:\n[ContextPrefixChangedEvent was merged into ContextChangedEvent]"));
        assertTrue(rebuilt.getFirst().contains("unresolved:\n[verify downstream listener]"));
    }

    /**
     * Long field values used to take the whole request down with a {@link StackOverflowError}: salvage
     * read the fields with {@code ((?:[^"\\]|\\.)*)}, a quantified alternation the JDK engine recurses
     * per repetition, so a few thousand characters of value were enough to exhaust the thread stack
     * (measured: safe at 1000, fatal at 3000 characters on a 1 MB stack). Every shape below is real
     * compact-model output: a value cut mid-string, a closed value inside an output whose tail was cut,
     * and an escape-dense value.
     */
    @Test
    void longFieldValuesAreSalvagedInsteadOfOverflowingTheStack() {
        String body = "x".repeat(40_000);

        ContextSummary cutMidValue = CompactSummaryResolver.resolve("{\"goal\": \"g\", \"summary\": \"" + body);
        assertNotNull(cutMidValue);
        assertEquals("g", cutMidValue.getGoal());
        assertTrue(cutMidValue.getSummary().length() <= 20_000, "fallback keeps its length cap");

        ContextSummary closedLongValue = CompactSummaryResolver.resolve(
                "{\"goal\": \"g\", \"summary\": \"" + body + "\", \"pending\": [\"task-");
        assertNotNull(closedLongValue);
        assertEquals(body, closedLongValue.getSummary());

        String escapeDense = "a\\\"b".repeat(10_000);
        ContextSummary escapedValue = CompactSummaryResolver.resolve(
                "{\"summary\": \"" + escapeDense + "\", \"pending\": [\"task-");
        assertNotNull(escapedValue);
        assertEquals("a\"b".repeat(10_000), escapedValue.getSummary());
    }

    private static ConversationManager stubManager(List<String> rebuilt) {
        return (ConversationManager) Proxy.newProxyInstance(
                ConversationManager.class.getClassLoader(),
                new Class<?>[]{ConversationManager.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("rebuildContext")) {
                        rebuilt.add((String) args[0]);
                    }
                    return null;
                });
    }
}
