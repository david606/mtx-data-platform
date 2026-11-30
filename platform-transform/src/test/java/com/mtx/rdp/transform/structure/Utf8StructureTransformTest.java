package com.mtx.rdp.transform.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformResult;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class Utf8StructureTransformTest {

    private final Utf8StructureTransform transform = new Utf8StructureTransform();

    @Test
    void acceptsUtf8Text() {
        TransformResult result = transform.transform(
                PipelineExecutionContext.create(),
                new IngestedPayload("order=1".getBytes(StandardCharsets.UTF_8), "store-a"));
        TransformResult.Accepted accepted = assertInstanceOf(TransformResult.Accepted.class, result);
        assertEquals("order=1", accepted.payload().structuredText());
    }

    @Test
    void rejectsMalformedUtf8() {
        TransformResult result = transform.transform(
                PipelineExecutionContext.create(),
                new IngestedPayload(new byte[] {(byte) 0xC3, (byte) 0x28}, "store-a"));
        TransformResult.Failed failed = assertInstanceOf(TransformResult.Failed.class, result);
        assertEquals("报文不是合法的 UTF-8 文本", failed.detail());
    }

    @Test
    void rejectsBlankText() {
        TransformResult result = transform.transform(
                PipelineExecutionContext.create(),
                new IngestedPayload(" \n".getBytes(StandardCharsets.UTF_8), "store-a"));
        TransformResult.Failed failed = assertInstanceOf(TransformResult.Failed.class, result);
        assertEquals("报文不是可解析文本", failed.detail());
    }
}
