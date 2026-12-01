package com.mtx.rdp.transform.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.mtx.rdp.core.pipeline.ContractTransformInput;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformResult;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class Utf8ContractTransformTest {

    private final Utf8ContractTransform transform = new Utf8ContractTransform();

    @Test
    void keepsUtf8TextAndDoesNotAddBusinessFields() {
        TransformResult result = transform.transform(
                PipelineExecutionContext.create(),
                input("order=1"));
        TransformResult.Accepted accepted = assertInstanceOf(TransformResult.Accepted.class, result);
        assertEquals("order=1", accepted.payload().structuredText());
        assertEquals("store-a", accepted.payload().sourceName());
    }

    @Test
    void rejectsMalformedUtf8WithoutGuessing() {
        TransformResult result = transform.transform(
                PipelineExecutionContext.create(),
                new ContractTransformInput(
                        "snapshot-1",
                        "cv-1",
                        new IngestedPayload(new byte[] {(byte) 0xC3, (byte) 0x28}, "store-a")));
        TransformResult.Failed failed = assertInstanceOf(TransformResult.Failed.class, result);
        assertEquals("报文不是合法的 UTF-8 文本", failed.detail());
    }

    private static ContractTransformInput input(String text) {
        return new ContractTransformInput(
                "snapshot-1",
                "cv-1",
                new IngestedPayload(text.getBytes(StandardCharsets.UTF_8), "store-a"));
    }
}
