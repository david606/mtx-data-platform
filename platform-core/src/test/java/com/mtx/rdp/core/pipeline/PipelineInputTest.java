package com.mtx.rdp.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PipelineInputTest {

    @Test
    void copiesBytesOnInputAndBetweenStages() {
        byte[] original = "order=1".getBytes(StandardCharsets.UTF_8);
        PipelineInput input = new PipelineInput(original, "store-a");
        original[0] = 'X';
        byte[] read = input.rawPayload();
        read[0] = 'Y';

        IngestedPayload ingested = new IngestedPayload(input.rawPayload(), input.sourceName());
        TransformedPayload transformed = new TransformedPayload(
                ingested.rawPayload(), ingested.sourceName(), "order=1");

        assertArrayEquals("order=1".getBytes(StandardCharsets.UTF_8), input.rawPayload());
        assertArrayEquals("order=1".getBytes(StandardCharsets.UTF_8), transformed.rawPayload());
        assertEquals("store-a", transformed.sourceName());
    }
}
