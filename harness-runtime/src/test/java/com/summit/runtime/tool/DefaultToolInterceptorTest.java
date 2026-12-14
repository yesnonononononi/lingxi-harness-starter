package com.summit.runtime.tool;

import com.summit.core.anno.Tool;
import com.summit.core.compact.TokenEstimator;
import com.summit.core.conversation.message.Message;
import com.summit.core.interceptor.InvocationContext;
import com.summit.core.tool.*;
import com.summit.runtime.conversation.DefaultTokenizer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DefaultToolInterceptorTest {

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

    @Tool(id = "dummy", name = "dummy", description = "dummy", executor = HeadTailDummyExecutor.class,
            maxOutput = 250, truncationMode = OutputTruncationMode.HEAD_TAIL, truncationHeadRatio = 0.2d)
    static final class HeadTailDummyExecutor implements ToolExecutor {
        @Override
        public ToolExecuteResult execute(ToolExecution toolExecution) {
            return ToolExecuteResult.success("");
        }
    }
}
