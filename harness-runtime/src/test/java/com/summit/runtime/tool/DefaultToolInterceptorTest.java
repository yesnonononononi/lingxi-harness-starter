package com.summit.runtime.tool;

import com.summit.core.anno.Tool;
import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.TokenEstimator;
import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.conversation.message.Message;
import com.summit.core.interceptor.InvocationContext;
import com.summit.core.tool.*;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.interceptor.DefaultInterceptorProcessor;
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
        assertEquals(ToolInterceptor.OUTERMOST, interceptor.order());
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
        interceptor.after(InvocationContext.<ToolExecution>builder()
                .context(ToolExecution.builder().toolDefinition(definition).build())
                .build(), result);

        assertTrue(result.isOutputTruncated());
        assertTrue(tokenizer.countText(result.getToolOutput()) <= 250);
        assertTrue(result.getToolOutput().startsWith("START\n"));
        assertTrue(result.getToolOutput().endsWith("\nEND"));
        assertTrue(result.getToolOutput().contains("[OUTPUT_TRUNCATED:"));
    }

    @Test
    void afterTruncatesDirectlyWhenNoInterceptorConsumedTheTicket() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        interceptor.pre(invocation);

        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));
        interceptor.after(invocation, result);

        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(result.isOutputTruncated());
        assertFalse(invocation.getContext().truncationTicket().orElseThrow().isConsumed());
    }

    @Test
    void afterReusesTheFrozenResultOfAConsumerThatLeftTheOutputAlone() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        interceptor.pre(invocation);

        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));
        ToolOutputTruncationTicket ticket = invocation.getContext().truncationTicket().orElseThrow();
        TruncatedText preview = ticket.consume(result.getToolOutput());
        interceptor.after(invocation, result);

        assertEquals(1, tokenizer.truncateCalls());
        assertEquals(preview.text(), result.getToolOutput());
        assertTrue(result.isOutputTruncated());
    }

    @Test
    void afterTruncatesAgainWhenAConsumerShrankTheOutputBelowTheBudget() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        interceptor.pre(invocation);

        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));
        invocation.getContext().truncationTicket().orElseThrow().consume(result.getToolOutput());
        result.setToolOutput("short");
        interceptor.after(invocation, result);

        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("short", result.getToolOutput());
        assertFalse(result.isOutputTruncated());
    }

    @Test
    void afterTruncatesAgainWhenAnEqualLengthRewriteChangedTheContent() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        interceptor.pre(invocation);

        ToolExecuteResult result = ToolExecuteResult.success("x".repeat(600));
        invocation.getContext().truncationTicket().orElseThrow().consume(result.getToolOutput());
        result.setToolOutput("y".repeat(600));
        interceptor.after(invocation, result);

        assertEquals(2, tokenizer.truncateCalls());
        assertTrue(result.getToolOutput().startsWith("y"));
        // The marker itself spells OUTPUT_TRUNCATED, so the claim is about the payload letters.
        assertFalse(result.getToolOutput().contains("x"));
        assertTrue(result.isOutputTruncated());
    }

    @Test
    void afterLeavesACompactionResultAloneAndTheTicketUnconsumed() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        interceptor.pre(invocation);

        String summary = "{\"summary\":\"" + "S".repeat(600) + "\"}";
        ToolExecuteResult result = ToolExecuteResult.success(summary, ToolResultType.CONTEXT_COMPACT);
        interceptor.after(invocation, result);

        assertEquals(summary, result.getToolOutput());
        assertFalse(result.isOutputTruncated());
        assertEquals(0, tokenizer.truncateCalls());
        assertFalse(invocation.getContext().truncationTicket().orElseThrow().isConsumed());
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
                    InvocationContext<ToolExecution> invocation = invocation(definition);
                    interceptor.pre(invocation);
                    ToolExecuteResult result = ToolExecuteResult.success(letter.repeat(600));
                    invocation.getContext().truncationTicket().orElseThrow().consume(result.getToolOutput());
                    interceptor.after(invocation, result);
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
    void interceptorChainOrdersRewriteConsumerAndBudgetEnforcementEndToEnd() throws Throwable {
        AtomicReference<String> observedFullOutput = new AtomicReference<>();
        AtomicReference<TruncatedText> observedPreview = new AtomicReference<>();

        ToolInterceptor rewriter = new ToolInterceptor() {
            @Override
            public void pre(InvocationContext<ToolExecution> invocationContext) {
            }

            @Override
            public void after(InvocationContext<ToolExecution> invocationContext, Object result) {
                ToolExecuteResult toolResult = (ToolExecuteResult) result;
                toolResult.setToolOutput(toolResult.getToolOutput().replace("secret", "masked"));
            }

            @Override
            public Integer order() {
                return 0;
            }
        };

        ToolInterceptor consumer = new ToolInterceptor() {
            @Override
            public void pre(InvocationContext<ToolExecution> invocationContext) {
            }

            @Override
            public void after(InvocationContext<ToolExecution> invocationContext, Object result) {
                ToolExecuteResult toolResult = (ToolExecuteResult) result;
                observedFullOutput.set(toolResult.getToolOutput());
                invocationContext.getContext().truncationTicket()
                        .ifPresent(ticket -> observedPreview.set(ticket.consume(toolResult.getToolOutput())));
            }

            @Override
            public Integer order() {
                return ToolInterceptor.OUTERMOST + 1;
            }
        };

        // Pass out of order to verify DefaultInterceptorProcessor sorts ascending for pre and reverses for after.
        DefaultInterceptorProcessor<ToolInterceptor, ToolExecution> processor =
                new DefaultInterceptorProcessor<>(List.of(rewriter, interceptor, consumer));

        String raw = "secret-" + "A".repeat(600);
        ToolExecutor executor = execution -> ToolExecuteResult.success(raw);
        InvocationContext<ToolExecution> invocation = InvocationContext.<ToolExecution>builder()
                .method(ToolExecutor.class.getMethod("execute", ToolExecution.class))
                .target(executor)
                .context(ToolExecution.builder().toolDefinition(headDefinition()).build())
                .build();

        ToolExecuteResult result = (ToolExecuteResult) processor.proceed(invocation);

        assertEquals("masked-" + "A".repeat(600), observedFullOutput.get());
        assertNotNull(observedPreview.get());
        assertTrue(observedPreview.get().truncated());
        assertEquals(observedPreview.get().text(), result.getToolOutput());
        assertTrue(result.isOutputTruncated());
        assertFalse(result.getToolOutput().contains("secret"));
        assertEquals(1, tokenizer.truncateCalls());
    }

    @Test
    void interceptorChainRecomputesAndClampsWhenRewriteRunsAfterConsumer() throws Throwable {
        ToolInterceptor consumer = new ToolInterceptor() {
            @Override
            public void pre(InvocationContext<ToolExecution> invocationContext) {
            }

            @Override
            public void after(InvocationContext<ToolExecution> invocationContext, Object result) {
                ToolExecuteResult toolResult = (ToolExecuteResult) result;
                invocationContext.getContext().truncationTicket()
                        .ifPresent(ticket -> ticket.consume(toolResult.getToolOutput()));
            }

            @Override
            public Integer order() {
                return ToolInterceptor.OUTERMOST + 2;
            }
        };

        ToolInterceptor shrinker = new ToolInterceptor() {
            @Override
            public void pre(InvocationContext<ToolExecution> invocationContext) {
            }

            @Override
            public void after(InvocationContext<ToolExecution> invocationContext, Object result) {
                ((ToolExecuteResult) result).setToolOutput("short");
            }

            @Override
            public Integer order() {
                return ToolInterceptor.OUTERMOST + 1;
            }
        };

        DefaultInterceptorProcessor<ToolInterceptor, ToolExecution> processor =
                new DefaultInterceptorProcessor<>(List.of(shrinker, consumer, interceptor));

        ToolExecutor executor = execution -> ToolExecuteResult.success("A".repeat(600));
        InvocationContext<ToolExecution> invocation = InvocationContext.<ToolExecution>builder()
                .method(ToolExecutor.class.getMethod("execute", ToolExecution.class))
                .target(executor)
                .context(ToolExecution.builder().toolDefinition(headDefinition()).build())
                .build();

        ToolExecuteResult result = (ToolExecuteResult) processor.proceed(invocation);

        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("short", result.getToolOutput());
        assertFalse(result.isOutputTruncated());
    }

    @Test
    void afterFallsBackToDirectTruncationWhenNoTicketWasAttached() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        ToolExecuteResult result = ToolExecuteResult.success("A".repeat(600));

        interceptor.after(invocation, result);

        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(result.isOutputTruncated());
        assertTrue(invocation.getContext().truncationTicket().isEmpty());
    }

    @Test
    void afterPreservesExistingTruncatedFlagWhenRewrittenOutputFitsBudget() {
        InvocationContext<ToolExecution> invocation = invocation(headDefinition());
        interceptor.pre(invocation);

        ToolExecuteResult result = ToolExecuteResult.builder()
                .code(1)
                .toolResultType(ToolResultType.NORMAL)
                .toolOutput("A".repeat(600))
                .outputTruncated(true)
                .build();
        invocation.getContext().truncationTicket().orElseThrow().consume(result.getToolOutput());
        result.setToolOutput("short");

        interceptor.after(invocation, result);

        assertEquals("short", result.getToolOutput());
        assertTrue(result.isOutputTruncated());
        assertEquals(2, tokenizer.truncateCalls());
    }

    private static InvocationContext<ToolExecution> invocation(ToolDefinition<?> definition) {
        return InvocationContext.<ToolExecution>builder()
                .context(ToolExecution.builder().toolDefinition(definition).build())
                .build();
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
