package com.summit.runtime.tool;

import com.summit.core.anno.Tool;
import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.TokenEstimator;
import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.conversation.message.Message;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.runtime.loop.LoopInterceptorProcessor;
import com.summit.core.tool.*;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.DefaultLoopInterceptorProcessor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DefaultToolInterceptorTest {

    private final CountingTokenizer tokenizer = new CountingTokenizer();
    private final DefaultToolInterceptor interceptor = new DefaultToolInterceptor(tokenizer);

    @Test
    void staysOutermostSoTheBudgetIsAppliedAfterEveryOtherInterceptor() {
        assertEquals(LoopInterceptor.OUTERMOST, interceptor.order());
    }

    @Test
    void headTailToolDefinitionTruncatesMiddleAndMarksOutputTruncated() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(new TokenEstimator() {
            @Override
            public int estimateText(String text) {
                return text == null ? 0 : text.length();
            }

            @Override
            public int estimateMessages(List<Message> messages) {
                return 0;
            }
        });
        DefaultToolInterceptor interceptor = new DefaultToolInterceptor(tokenizer);
        ToolDefinition<HeadTailDummyExecutor> definition = new AnnotationToolDefinitionFactory(new com.fasterxml.jackson.databind.ObjectMapper())
                .create(HeadTailDummyExecutor.class.getAnnotation(Tool.class), new HeadTailDummyExecutor());

        ToolExecuteResult result = ToolExecuteResult.success("START\n" + "M".repeat(600) + "\nEND");
        interceptor.onAfterToolExecution(call(definition), result);

        assertTrue(result.isOutputTruncated());
        assertTrue(tokenizer.countText(result.getToolOutput()) <= 250);
        assertTrue(result.getToolOutput().startsWith("START\n"));
        assertTrue(result.getToolOutput().endsWith("\nEND"));
        assertTrue(result.getToolOutput().contains("[OUTPUT_TRUNCATED:"));
    }

    @Test
    void afterTruncatesDirectlyWhenNoInterceptorConsumedTheTicket() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));
        interceptor.onAfterToolExecution(execution, result);

        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(result.isOutputTruncated());
        assertFalse(execution.truncationTicket().orElseThrow().isConsumed());
    }

    @Test
    void afterReusesTheFrozenResultOfAConsumerThatLeftTheOutputAlone() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));
        ToolOutputTruncationTicket ticket = execution.truncationTicket().orElseThrow();
        TruncatedText preview = ticket.consume(result.getToolOutput());
        interceptor.onAfterToolExecution(execution, result);

        assertEquals(1, tokenizer.truncateCalls());
        assertEquals(preview.text(), result.getToolOutput());
        assertTrue(result.isOutputTruncated());
    }

    @Test
    void afterTruncatesAgainWhenAConsumerShrankTheOutputBelowTheBudget() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));
        execution.truncationTicket().orElseThrow().consume(result.getToolOutput());
        result.setToolOutput("short");
        interceptor.onAfterToolExecution(execution, result);

        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("short", result.getToolOutput());
        assertFalse(result.isOutputTruncated());
    }

    @Test
    void afterTruncatesAgainWhenAnEqualLengthRewriteChangedTheContent() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        ToolExecuteResult result = ToolExecuteResult.success("x".repeat(600));
        execution.truncationTicket().orElseThrow().consume(result.getToolOutput());
        result.setToolOutput("y".repeat(600));
        interceptor.onAfterToolExecution(execution, result);

        assertEquals(2, tokenizer.truncateCalls());
        assertTrue(result.getToolOutput().startsWith("y"));
        // The marker itself spells OUTPUT_TRUNCATED, so the claim is about the payload letters.
        assertFalse(result.getToolOutput().contains("x"));
        assertTrue(result.isOutputTruncated());
    }

    @Test
    void afterLeavesACompactionResultAloneAndTheTicketUnconsumed() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        String summary = "{\"summary\":\"" + "S".repeat(600) + "\"}";
        ToolExecuteResult result = ToolExecuteResult.success(summary, ToolResultType.CONTEXT_COMPACT);
        interceptor.onAfterToolExecution(execution, result);

        assertEquals(summary, result.getToolOutput());
        assertFalse(result.isOutputTruncated());
        assertEquals(0, tokenizer.truncateCalls());
        assertFalse(execution.truncationTicket().orElseThrow().isConsumed());
    }

    @Test
    void anExecutorThatReturnedNothingLeavesTheInterceptorIdle() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        assertDoesNotThrow(() -> interceptor.onAfterToolExecution(execution, null));
        assertEquals(0, tokenizer.truncateCalls());
    }

    @Test
    void concurrentCallsKeepTheirOwnTicket() throws Exception {
        ToolDefinition<?> definition = headDefinition();
        int calls = 8;
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<String>> outcomes = new ArrayList<>();
            for (int i = 0; i < calls; i++) {
                String letter = String.valueOf((char) ('a' + i));
                outcomes.add(pool.submit(() -> {
                    ToolExecution execution = call(definition);
                    interceptor.onBeforeToolExecution(execution);
                    ToolExecuteResult result = ToolExecuteResult.success(letter.repeat(600));
                    execution.truncationTicket().orElseThrow().consume(result.getToolOutput());
                    interceptor.onAfterToolExecution(execution, result);
                    return result.getToolOutput();
                }));
            }
            for (int i = 0; i < calls; i++) {
                String output = outcomes.get(i).get();
                String own = String.valueOf((char) ('a' + i));
                assertTrue(output.startsWith(own.repeat(20)), output);
                for (int other = 0; other < calls; other++) {
                    if (other == i) {
                        continue;
                    }
                    assertFalse(output.contains(String.valueOf((char) ('a' + other))), output);
                }
            }
        } finally {
            pool.shutdown();
        }
        assertEquals(calls, tokenizer.truncateCalls());
    }

    @Test
    void interceptorChainOrdersRewriteConsumerAndBudgetEnforcementEndToEnd() {
        AtomicReference<String> observedFullOutput = new AtomicReference<>();
        AtomicReference<TruncatedText> observedPreview = new AtomicReference<>();

        LoopInterceptor rewriter = ToolPhaseStubs.after(0, (call, result) ->
                result.setToolOutput(result.getToolOutput().replace("secret", "masked")));

        LoopInterceptor consumer = ToolPhaseStubs.after(LoopInterceptor.OUTERMOST + 1, (call, result) -> {
            observedFullOutput.set(result.getToolOutput());
            call.truncationTicket().ifPresent(ticket -> observedPreview.set(ticket.consume(result.getToolOutput())));
        });

        // Pass out of order to verify the processor sorts ascending for the before hook and reverses for after.
        LoopInterceptorProcessor processor =
                new DefaultLoopInterceptorProcessor(List.of(rewriter, interceptor, consumer));

        String raw = "secret-" + "A".repeat(600);
        ToolExecutor executor = execution -> ToolExecuteResult.success(raw);
        ToolExecution execution = call(headDefinition());

        assertNull(processor.onBeforeToolExecution(execution));
        ToolExecuteResult result = executor.execute(execution);
        processor.onAfterToolExecution(execution, result);

        assertEquals("masked-" + "A".repeat(600), observedFullOutput.get());
        assertNotNull(observedPreview.get());
        assertTrue(observedPreview.get().truncated());
        assertEquals(observedPreview.get().text(), result.getToolOutput());
        assertTrue(result.isOutputTruncated());
        assertFalse(result.getToolOutput().contains("secret"));
        assertEquals(1, tokenizer.truncateCalls());
    }

    @Test
    void interceptorChainRecomputesAndClampsWhenRewriteRunsAfterConsumer() {
        LoopInterceptor consumer = ToolPhaseStubs.after(LoopInterceptor.OUTERMOST + 2, (call, result) ->
                call.truncationTicket().ifPresent(ticket -> ticket.consume(result.getToolOutput())));

        LoopInterceptor shrinker = ToolPhaseStubs.after(LoopInterceptor.OUTERMOST + 1,
                (call, result) -> result.setToolOutput("short"));

        LoopInterceptorProcessor processor =
                new DefaultLoopInterceptorProcessor(List.of(shrinker, consumer, interceptor));

        ToolExecutor executor = execution -> ToolExecuteResult.success("A".repeat(600));
        ToolExecution execution = call(headDefinition());

        assertNull(processor.onBeforeToolExecution(execution));
        ToolExecuteResult result = executor.execute(execution);
        processor.onAfterToolExecution(execution, result);

        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("short", result.getToolOutput());
        assertFalse(result.isOutputTruncated());
    }

    @Test
    void afterFallsBackToDirectTruncationWhenNoTicketWasAttached() {
        ToolExecution execution = call(headDefinition());
        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));

        interceptor.onAfterToolExecution(execution, result);

        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(result.isOutputTruncated());
        assertTrue(execution.truncationTicket().isEmpty());
    }

    @Test
    void afterPreservesExistingTruncatedFlagWhenRewrittenOutputFitsBudget() {
        ToolExecution execution = call(headDefinition());
        interceptor.onBeforeToolExecution(execution);

        ToolExecuteResult result = ToolExecuteResult.builder()
                .code(1)
                .toolResultType(ToolResultType.NORMAL)
                .toolOutput("A".repeat(600))
                .outputTruncated(true)
                .build();
        execution.truncationTicket().orElseThrow().consume(result.getToolOutput());
        result.setToolOutput("short");

        interceptor.onAfterToolExecution(execution, result);

        assertEquals("short", result.getToolOutput());
        assertTrue(result.isOutputTruncated());
        assertEquals(2, tokenizer.truncateCalls());
    }

    private static ToolExecution call(ToolDefinition<?> definition) {
        return ToolExecution.builder().toolDefinition(definition).build();
    }

    private static ToolDefinition<HeadDummyExecutor> headDefinition() {
        return new AnnotationToolDefinitionFactory(new com.fasterxml.jackson.databind.ObjectMapper())
                .create(HeadDummyExecutor.class.getAnnotation(Tool.class), new HeadDummyExecutor());
    }

    /** Delegates to the production tokenizer and counts the truncation calls the chain makes. */
    private static final class CountingTokenizer implements Tokenizer {

        private final DefaultTokenizer delegate = new DefaultTokenizer();
        private final AtomicInteger truncateCalls = new AtomicInteger();

        int truncateCalls() {
            return truncateCalls.get();
        }

        @Override
        public TruncatedText truncate(String output, int maxOutput, OutputTruncation truncation) {
            truncateCalls.incrementAndGet();
            return delegate.truncate(output, maxOutput, truncation);
        }

        @Override
        public String truncate(String output, int maxOutput) {
            return delegate.truncate(output, maxOutput);
        }

        @Override
        public int count(List<Message> messages) {
            return delegate.count(messages);
        }

        @Override
        public int count(List<Message> messages, List<ToolDefinition<?>> tools) {
            return delegate.count(messages, tools);
        }

        @Override
        public int countText(String text) {
            return delegate.countText(text);
        }

        @Override
        public double calcCurrentTokenRatio(List<Message> messages, List<ToolDefinition<?>> tools, int maxTokens) {
            return delegate.calcCurrentTokenRatio(messages, tools, maxTokens);
        }

        @Override
        public ContextUsageMetric usage(List<Message> messages, List<ToolDefinition<?>> tools, Integer maxTokens) {
            return delegate.usage(messages, tools, maxTokens);
        }
    }

    @Tool(id = "dummy-head", name = "dummy-head", description = "dummy", executor = HeadDummyExecutor.class, maxOutput = 60)
    static final class HeadDummyExecutor implements ToolExecutor {
        @Override
        public ToolExecuteResult execute(ToolExecution toolExecution) {
            return ToolExecuteResult.success("");
        }
    }

    @Tool(id = "dummy", name = "dummy", description = "dummy", executor = HeadTailDummyExecutor.class,
            maxOutput = 250, truncationMode = OutputTruncationMode.HEAD_TAIL, truncationHeadRatio = 0.2d)
    static final class HeadTailDummyExecutor implements ToolExecutor {
        @Override
        public ToolExecuteResult execute(ToolExecution toolExecution) {
            return ToolExecuteResult.success("");
        }
    }
}
