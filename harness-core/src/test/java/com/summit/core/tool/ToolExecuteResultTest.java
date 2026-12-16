package com.summit.core.tool;

import com.summit.core.agent.Image;
import com.summit.core.json.ExecutionJson;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The result factories are the only place the {@code code} / {@code toolResultType} defaults are
 * decided: every overload that omits a type must fall back to {@code NORMAL}, never to {@code null}.
 */
class ToolExecuteResultTest {

    @Test
    void promiseIsASuccessfulPlaceholderResult() {
        ToolExecuteResult result = ToolExecuteResult.promise("waiting");

        assertTrue(result.isSuccess());
        assertTrue(result.isPromise());
        assertEquals(ToolResultType.PROMISE, result.getToolResultType());
        assertEquals("waiting", result.getToolOutput());
    }

    @Test
    void finishIsASuccessfulResultThatEndsTheLoop() {
        ToolExecuteResult result = ToolExecuteResult.finish("finished");

        assertTrue(result.isSuccess());
        assertTrue(result.isFinish());
        assertFalse(result.isPromise());
        assertEquals(ToolResultType.FINISH, result.getToolResultType());
        assertEquals("finished", result.getToolOutput());
    }

    @Test
    void plainSuccessAndErrorFallBackToANormalResultType() {
        ToolExecuteResult ok = ToolExecuteResult.success("ok");
        assertTrue(ok.isSuccess());
        assertEquals(1, ok.getCode());
        assertEquals(ToolResultType.NORMAL, ok.getToolResultType());

        ToolExecuteResult failed = ToolExecuteResult.err("boom");
        assertFalse(failed.isSuccess());
        assertEquals(0, failed.getCode());
        assertEquals(ToolResultType.NORMAL, failed.getToolResultType());
        assertEquals("boom", failed.getToolOutput());
    }

    @Test
    void toolMetaDataRidesAlongOnSuccessErrorAndPromise() {
        Map<String, Object> metaData = Map.of("delegation", "sub-1");

        assertEquals(metaData,
                ToolExecuteResult.success("ok", ToolResultType.NORMAL, metaData).getToolMetaData());
        assertEquals(metaData,
                ToolExecuteResult.err("boom", ToolResultType.NORMAL, metaData).getToolMetaData());
        assertEquals(metaData, ToolExecuteResult.promise("waiting", metaData).getToolMetaData());
    }

    @Test
    void imagesAreAttachedAfterTheTextResultAndNeverRendered() throws Exception {
        ToolExecuteResult result = ToolExecuteResult.success("ok")
                .withImages(List.of(ToolImage.of(Image.from("QUJD"), "a.png (2x2)")));

        assertTrue(result.hasImages());
        assertEquals(1, result.getImages().size());
        assertEquals("a.png (2x2)", result.getImages().getFirst().caption());

        // The payload must not reach logs or serialized payloads; toolMetaData is the channel for
        // facts small enough to publish.
        assertFalse(result.toString().contains("QUJD"), "base64 must not reach logs");
        String json = ExecutionJson.newObjectMapper().writeValueAsString(result);
        assertFalse(json.contains("QUJD"), "base64 must not reach serialized payloads");
    }

    @Test
    void noImagesReadsBackAsAnEmptyList() {
        assertFalse(ToolExecuteResult.success("ok").hasImages());
        assertTrue(ToolExecuteResult.success("ok").getImages().isEmpty());
        assertTrue(ToolExecuteResult.success("ok").withImages(null).getImages().isEmpty());
        assertTrue(ToolExecuteResult.success("ok").withImages(List.of()).getImages().isEmpty());
    }

    @Test
    void withImagesCopiesSoTheExecutorCannotMutateTheResultLater() {
        List<ToolImage> images = new ArrayList<>(List.of(ToolImage.of(Image.from("QUJD"))));

        ToolExecuteResult result = ToolExecuteResult.success("ok").withImages(images);
        images.clear();

        assertEquals(1, result.getImages().size());
    }
}
