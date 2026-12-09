package com.summit.core.agent;

import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.conversation.event.ExecutionTiming;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Execution-level timing aggregation: first-round TTFT, summed model clock, round count. */
class ExecutionModelMetricsTest {

    private static Execution execution() {
        return Execution.builder().agentRequest(AgentRequest.builder().build()).build();
    }

    @Test
    void firstRoundSuppliesTtftAndModelClockIsSummed() {
        Execution execution = execution();

        execution.recordModelMetrics(ResponseMetrics.streaming(400, 1200));
        execution.recordModelMetrics(ResponseMetrics.streaming(250, 800));

        ExecutionTiming timing = execution.toTiming();
        assertEquals(400L, timing.firstTokenMillis(), "TTFT comes from the first round only");
        assertEquals(2000L, timing.modelMillis());
        assertEquals(2, timing.roundCount());
        assertEquals(1350L, timing.generationMillis(),
                "each round contributes its own output minus its own TTFT: (1200-400)+(800-250)");
    }

    @Test
    void nullRoundIsIgnoredAndNonStreamingCarriesNoTtft() {
        Execution execution = execution();

        execution.recordModelMetrics(null);
        execution.recordModelMetrics(ResponseMetrics.nonStreaming(600));

        ExecutionTiming timing = execution.toTiming();
        assertNull(timing.firstTokenMillis(), "non-streaming reports no first token");
        assertEquals(600L, timing.modelMillis());
        assertEquals(1, timing.roundCount(), "a null round is not counted");
        assertEquals(600L, timing.generationMillis(), "non-streaming generation is the whole output span");
    }
}
