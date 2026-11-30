package com.mtx.rdp.connector.memory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineInput;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class InMemoryMessageConnectorTest {

    @Test
    void keepsSourceBytesUnchanged() {
        byte[] raw = "order=1".getBytes(StandardCharsets.UTF_8);
        PipelineInput input = new PipelineInput(raw, "store-a");
        raw[0] = 'X';
        ConnectorResult result = new InMemoryMessageConnector().receive(PipelineExecutionContext.create(), input);
        ConnectorResult.Accepted accepted = assertInstanceOf(ConnectorResult.Accepted.class, result);
        assertEquals("store-a", accepted.payload().sourceName());
        assertArrayEquals("order=1".getBytes(StandardCharsets.UTF_8), accepted.payload().rawPayload());
    }

    @Test
    void rejectsIncompleteInput() {
        ConnectorResult result = new InMemoryMessageConnector().receive(null, null);
        ConnectorResult.Failed failed = assertInstanceOf(ConnectorResult.Failed.class, result);
        assertEquals("接入输入不完整", failed.detail());
    }
}
