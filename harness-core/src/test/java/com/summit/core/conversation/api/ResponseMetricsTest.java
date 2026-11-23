package com.summit.core.conversation.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ResponseMetricsTest {

    @Test
    void streamingDerivesGenerationSpanAndDecodeRate() {
        ResponseMetrics metrics = ResponseMetrics.streaming(400, 6400);

        assertEquals(6000, metrics.generationMillis());
        assertEquals(200d, metrics.tokenRate(1200), 0.001);
    }

    @Test
    void nonStreamingHasNoTtftAndWholeCallIsGeneration() {
        ResponseMetrics metrics = ResponseMetrics.nonStreaming(2000);

        assertNull(metrics.firstTokenMillis());
        assertEquals(2000, metrics.generationMillis());
    }

    @Test
    void unknownSpanYieldsZeroRateInsteadOfDivisionByZero() {
        assertEquals(0d, ResponseMetrics.streaming(0, 0).tokenRate(10), 0.0001);
    }
}
