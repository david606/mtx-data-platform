package com.mtx.rdp.worker.kafka;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.mtx.rdp.core.consumption.ConsumptionDisposition;
import com.mtx.rdp.core.consumption.ConsumptionHandling;
import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.ConnectorStage;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.QualityStage;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformStage;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PipelineMessageHandlerTest {

    @Test
    void successKeepsBytesAndConfiguredSource() {
        RecordingPipeline pipeline = new RecordingPipeline();
        PipelineMessageHandler handler = new PipelineMessageHandler(pipeline.pipeline(), "store-a");
        byte[] value = "order=1".getBytes(StandardCharsets.UTF_8);
        ConsumptionHandling handling = handler.handle(value);
        value[0] = 'X';

        assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, handling.disposition());
        assertArrayEquals("order=1".getBytes(StandardCharsets.UTF_8), pipeline.values.get(0));
        assertEquals("store-a", pipeline.sources.get(0));
    }

    @Test
    void repeatedDeliveryDoesNotCreateBusinessIdentity() {
        RecordingPipeline pipeline = new RecordingPipeline();
        PipelineMessageHandler handler = new PipelineMessageHandler(pipeline.pipeline(), "store-a");
        byte[] value = "order=1".getBytes(StandardCharsets.UTF_8);
        ConsumptionHandling first = handler.handle(value);
        ConsumptionHandling second = handler.handle(value.clone());

        assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, first.disposition());
        assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, second.disposition());
        assertNotEquals(first.executionId(), second.executionId());
        assertEquals(List.of("store-a", "store-a"), pipeline.sources);
    }

    @Test
    void pipelineRejectionAndFailureStayDistinct() {
        RecordingPipeline rejected = new RecordingPipeline();
        rejected.outcome = PipelineOutcome.QUALITY_REJECTED;
        ConsumptionHandling rejection = new PipelineMessageHandler(rejected.pipeline(), "store-a")
                .handle("order=1".getBytes(StandardCharsets.UTF_8));
        assertEquals(ConsumptionDisposition.PIPELINE_REJECTED, rejection.disposition());

        RecordingPipeline failed = new RecordingPipeline();
        failed.outcome = PipelineOutcome.WRITER_FAILED;
        ConsumptionHandling failure = new PipelineMessageHandler(failed.pipeline(), "store-a")
                .handle("order=1".getBytes(StandardCharsets.UTF_8));
        assertEquals(ConsumptionDisposition.PIPELINE_FAILED, failure.disposition());
    }

    @Test
    void adapterExceptionDoesNotLookLikePipelineSuccess() {
        ConsumptionHandling handling = new PipelineMessageHandler(
                input -> {
                    throw new IllegalStateException("接入适配失败");
                },
                "store-a").handle("order=1".getBytes(StandardCharsets.UTF_8));
        assertEquals(ConsumptionDisposition.ADAPTER_FAILED, handling.disposition());
        assertEquals("接入适配失败", handling.detail());
        assertNull(handling.executionId());
    }

    @Test
    void emptyValueIsInvalidAndSkipsPipeline() {
        RecordingPipeline pipeline = new RecordingPipeline();
        ConsumptionHandling handling = new PipelineMessageHandler(pipeline.pipeline(), "store-a").handle(new byte[0]);
        assertEquals(ConsumptionDisposition.INPUT_INVALID, handling.disposition());
        assertNull(handling.executionId());
        assertEquals(0, pipeline.values.size());
    }

    private static final class RecordingPipeline
            implements ConnectorStage, TransformStage, QualityStage, WriterStage {

        private PipelineOutcome outcome = PipelineOutcome.SUCCEEDED;

        private final List<byte[]> values = new ArrayList<>();

        private final List<String> sources = new ArrayList<>();

        private SinglePassPipeline pipeline() {
            return new SinglePassPipeline(this, this, this, this);
        }

        @Override
        public ConnectorResult receive(PipelineExecutionContext context, PipelineInput input) {
            values.add(input.rawPayload());
            sources.add(input.sourceName());
            return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
        }

        @Override
        public TransformResult transform(PipelineExecutionContext context, IngestedPayload ingested) {
            return TransformResult.accepted(new TransformedPayload(
                    ingested.rawPayload(), ingested.sourceName(), "order=1"));
        }

        @Override
        public QualityResult check(PipelineExecutionContext context, TransformedPayload transformed) {
            if (outcome == PipelineOutcome.QUALITY_REJECTED) {
                return QualityResult.rejected("结构缺少字段");
            }
            return QualityResult.passed(transformed);
        }

        @Override
        public WriteResult write(PipelineExecutionContext context, TransformedPayload accepted) {
            if (outcome == PipelineOutcome.WRITER_FAILED) {
                return WriteResult.failed("写入失败");
            }
            return WriteResult.accepted("memory");
        }
    }
}
