package com.mtx.rdp.writer.memory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class InMemoryRecordWriterTest {

    @Test
    void storesACopyAndReturnsMemoryReceipt() {
        InMemoryRecordWriter writer = new InMemoryRecordWriter();
        PipelineExecutionContext context = PipelineExecutionContext.create();
        byte[] raw = "order=1".getBytes(StandardCharsets.UTF_8);
        WriteResult result = writer.write(context, new TransformedPayload(raw, "store-a", "order=1"));
        raw[0] = 'X';
        WriteResult.Accepted accepted = assertInstanceOf(WriteResult.Accepted.class, result);
        assertEquals("memory:" + context.executionId(), accepted.receipt());
        assertEquals(1, writer.stored().size());
        assertArrayEquals("order=1".getBytes(StandardCharsets.UTF_8), writer.stored().get(0).rawPayload());
    }

    @Test
    void rejectsMissingInput() {
        WriteResult result = new InMemoryRecordWriter().write(null, null);
        WriteResult.Failed failed = assertInstanceOf(WriteResult.Failed.class, result);
        assertEquals("写入输入不完整", failed.detail());
    }
}
