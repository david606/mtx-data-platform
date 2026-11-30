package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.connector.memory.InMemoryMessageConnector;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8StructureTransform;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class InMemoryPipelineAssemblyTest {

    @Test
    void workerCanAssembleTheMemoryStages() {
        InMemoryRecordWriter writer = new InMemoryRecordWriter();
        SinglePassPipeline pipeline = new SinglePassPipeline(
                new InMemoryMessageConnector(),
                new Utf8StructureTransform(),
                new RequiredStructureCheck(),
                writer);
        PipelineExecutionResult succeeded = pipeline.execute(
                new PipelineInput("order=1".getBytes(StandardCharsets.UTF_8), "store-a"));
        PipelineExecutionResult rejected = pipeline.execute(
                new PipelineInput("hello".getBytes(StandardCharsets.UTF_8), "store-a"));

        assertEquals(PipelineOutcome.SUCCEEDED, succeeded.outcome());
        assertEquals(PipelineOutcome.QUALITY_REJECTED, rejected.outcome());
        assertEquals(1, writer.stored().size());
        assertEquals(succeeded.executionId(), writer.stored().get(0).executionId());
        assertTrue(writer.stored().stream().noneMatch(record -> rejected.executionId().equals(record.executionId())));
    }
}
