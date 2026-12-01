package com.mtx.rdp.pipeline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.ConnectorStage;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.QualityStage;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformStage;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SinglePassPipelineTest {

    @Test
    void successRunsStagesInOrderAndKeepsBytes() {
        Stages stages = new Stages();
        byte[] raw = bytes("order=1");
        PipelineInput input = new PipelineInput(raw, "store-a");
        raw[0] = 'X';

        PipelineExecutionResult result = stages.pipeline().execute(input);

        assertEquals(PipelineOutcome.SUCCEEDED, result.outcome());
        assertEquals(List.of("connector", "transform", "quality", "writer"), stages.order(result.executionId()));
        assertArrayEquals(bytes("order=1"), stages.connectorBytes.get(result.executionId()));
        assertArrayEquals(bytes("order=1"), stages.transformBytes.get(result.executionId()));
        assertArrayEquals(bytes("order=1"), stages.qualityBytes.get(result.executionId()));
        assertArrayEquals(bytes("order=1"), stages.writerBytes.get(result.executionId()));
        assertEquals("order=1", stages.writerText.get(result.executionId()));
        assertEquals("store-a", stages.writerSource.get(result.executionId()));
    }

    @Test
    void connectorFailureStopsLaterStages() {
        Stages stages = new Stages();
        stages.connectorMode = Mode.FAIL;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.CONNECTOR_FAILED, result.outcome());
        assertEquals(List.of("connector"), stages.order(result.executionId()));
    }

    @Test
    void transformFailureStopsQualityAndWriter() {
        Stages stages = new Stages();
        stages.transformMode = Mode.FAIL;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.TRANSFORM_FAILED, result.outcome());
        assertEquals(List.of("connector", "transform"), stages.order(result.executionId()));
        assertFalse(stages.order(result.executionId()).contains("quality"));
        assertFalse(stages.order(result.executionId()).contains("writer"));
    }

    @Test
    void qualityRejectionDoesNotCallWriter() {
        Stages stages = new Stages();
        stages.qualityMode = Mode.REJECT;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.QUALITY_REJECTED, result.outcome());
        assertEquals(List.of("connector", "transform", "quality"), stages.order(result.executionId()));
    }

    @Test
    void qualityExceptionDoesNotCallWriter() {
        Stages stages = new Stages();
        stages.qualityMode = Mode.THROW;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.QUALITY_FAILED, result.outcome());
        assertEquals("质量检查异常", result.detail());
        assertEquals(List.of("connector", "transform", "quality"), stages.order(result.executionId()));
    }

    @Test
    void qualityIndeterminateDoesNotCallWriter() {
        Stages stages = new Stages();
        stages.qualityMode = Mode.INDETERMINATE;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.QUALITY_INDETERMINATE, result.outcome());
        assertEquals("质量无法判断", result.detail());
        assertEquals(List.of("connector", "transform", "quality"), stages.order(result.executionId()));
    }

    @Test
    void writerFailureReturnsWriterFailed() {
        Stages stages = new Stages();
        stages.writerMode = Mode.FAIL;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.WRITER_FAILED, result.outcome());
        assertEquals(List.of("connector", "transform", "quality", "writer"), stages.order(result.executionId()));
    }

    @Test
    void connectorExceptionStopsLaterStages() {
        Stages stages = new Stages();
        stages.connectorMode = Mode.THROW;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.CONNECTOR_FAILED, result.outcome());
        assertEquals("接入异常", result.detail());
        assertEquals(List.of("connector"), stages.order(result.executionId()));
    }

    @Test
    void transformExceptionStopsQualityAndWriter() {
        Stages stages = new Stages();
        stages.transformMode = Mode.THROW;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.TRANSFORM_FAILED, result.outcome());
        assertEquals("转换异常", result.detail());
        assertEquals(List.of("connector", "transform"), stages.order(result.executionId()));
    }

    @Test
    void writerExceptionReturnsWriterFailed() {
        Stages stages = new Stages();
        stages.writerMode = Mode.THROW;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(PipelineOutcome.WRITER_FAILED, result.outcome());
        assertEquals("写入异常", result.detail());
        assertEquals(List.of("connector", "transform", "quality", "writer"), stages.order(result.executionId()));
    }

    @Test
    void nullStageResultsStopThePipeline() {
        assertNullStops(Mode.NULL, Mode.PASS, Mode.PASS, Mode.PASS, PipelineOutcome.CONNECTOR_FAILED, "接入结果为空",
                List.of("connector"));
        assertNullStops(Mode.PASS, Mode.NULL, Mode.PASS, Mode.PASS, PipelineOutcome.TRANSFORM_FAILED, "转换结果为空",
                List.of("connector", "transform"));
        assertNullStops(Mode.PASS, Mode.PASS, Mode.NULL, Mode.PASS, PipelineOutcome.QUALITY_FAILED, "质量结果为空",
                List.of("connector", "transform", "quality"));
        assertNullStops(Mode.PASS, Mode.PASS, Mode.PASS, Mode.NULL, PipelineOutcome.WRITER_FAILED, "写入结果为空",
                List.of("connector", "transform", "quality", "writer"));
    }

    @Test
    void emptyInputIsRejectedBeforeStages() {
        Stages stages = new Stages();
        assertRejected(stages.pipeline().execute(null));
        assertRejected(stages.pipeline().execute(new PipelineInput(null, "store-a")));
        assertRejected(stages.pipeline().execute(new PipelineInput(new byte[0], "store-a")));
        assertRejected(stages.pipeline().execute(new PipelineInput(bytes("order=1"), " ")));
        assertTrue(stages.orderByExecution.isEmpty());
    }

    @Test
    void upstreamOutputReachesTheNextStage() {
        Stages stages = new Stages();
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertArrayEquals(stages.connectorBytes.get(result.executionId()), stages.transformBytes.get(result.executionId()));
        assertEquals("order=1", stages.qualityText.get(result.executionId()));
        assertEquals(stages.qualityText.get(result.executionId()), stages.writerText.get(result.executionId()));
    }

    @Test
    void consecutiveExecutionsUseSeparateContexts() {
        Stages stages = new Stages();
        PipelineExecutionResult first = stages.pipeline().execute(input("order=1"));
        PipelineExecutionResult second = stages.pipeline().execute(new PipelineInput(bytes("order=2"), "store-b"));
        assertNotEquals(first.executionId(), second.executionId());
        assertArrayEquals(bytes("order=1"), stages.writerBytes.get(first.executionId()));
        assertArrayEquals(bytes("order=2"), stages.writerBytes.get(second.executionId()));
        assertEquals("store-a", stages.writerSource.get(first.executionId()));
        assertEquals("store-b", stages.writerSource.get(second.executionId()));
    }

    @Test
    void parallelExecutionsDoNotShareContext() throws Exception {
        Stages stages = new Stages();
        stages.entered = new CountDownLatch(2);
        stages.release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<PipelineExecutionResult> first = pool.submit(() -> stages.pipeline().execute(input("order=1")));
            Future<PipelineExecutionResult> second = pool.submit(
                    () -> stages.pipeline().execute(new PipelineInput(bytes("order=2"), "store-b")));
            assertTrue(stages.entered.await(5, TimeUnit.SECONDS));
            stages.release.countDown();
            PipelineExecutionResult firstResult = first.get(5, TimeUnit.SECONDS);
            PipelineExecutionResult secondResult = second.get(5, TimeUnit.SECONDS);
            assertNotEquals(firstResult.executionId(), secondResult.executionId());
            assertArrayEquals(bytes("order=1"), stages.connectorBytes.get(firstResult.executionId()));
            assertArrayEquals(bytes("order=2"), stages.connectorBytes.get(secondResult.executionId()));
            assertEquals(PipelineOutcome.SUCCEEDED, firstResult.outcome());
            assertEquals(PipelineOutcome.SUCCEEDED, secondResult.outcome());
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertRejected(PipelineExecutionResult result) {
        assertEquals(PipelineOutcome.INPUT_REJECTED, result.outcome());
        assertEquals(SinglePassPipeline.INPUT_DETAIL, result.detail());
        assertNull(result.executionId());
    }

    private static void assertNullStops(
            Mode connector,
            Mode transform,
            Mode quality,
            Mode writer,
            PipelineOutcome outcome,
            String detail,
            List<String> order) {
        Stages stages = new Stages();
        stages.connectorMode = connector;
        stages.transformMode = transform;
        stages.qualityMode = quality;
        stages.writerMode = writer;
        PipelineExecutionResult result = stages.pipeline().execute(input("order=1"));
        assertEquals(outcome, result.outcome());
        assertEquals(detail, result.detail());
        assertEquals(order, stages.order(result.executionId()));
    }

    private static PipelineInput input(String text) {
        return new PipelineInput(bytes(text), "store-a");
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private enum Mode {
        PASS,
        FAIL,
        REJECT,
        INDETERMINATE,
        THROW,
        NULL
    }

    private static final class Stages implements ConnectorStage, TransformStage, QualityStage, WriterStage {

        private Mode connectorMode = Mode.PASS;

        private Mode transformMode = Mode.PASS;

        private Mode qualityMode = Mode.PASS;

        private Mode writerMode = Mode.PASS;

        private final ConcurrentHashMap<String, List<String>> orderByExecution = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, byte[]> connectorBytes = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, byte[]> transformBytes = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, byte[]> qualityBytes = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, byte[]> writerBytes = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, String> qualityText = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, String> writerText = new ConcurrentHashMap<>();

        private final ConcurrentHashMap<String, String> writerSource = new ConcurrentHashMap<>();

        private CountDownLatch entered;

        private CountDownLatch release;

        private SinglePassPipeline pipeline() {
            return new SinglePassPipeline(this, this, this, this);
        }

        private List<String> order(String executionId) {
            return List.copyOf(orderByExecution.get(executionId));
        }

        private void mark(String executionId, String stage) {
            orderByExecution.computeIfAbsent(executionId, ignored -> new java.util.ArrayList<>()).add(stage);
        }

        @Override
        public ConnectorResult receive(PipelineExecutionContext context, PipelineInput input) {
            mark(context.executionId(), "connector");
            connectorBytes.put(context.executionId(), input.rawPayload());
            if (entered != null) {
                entered.countDown();
                await(release);
            }
            if (connectorMode == Mode.THROW) {
                throw new IllegalStateException("接入异常");
            }
            if (connectorMode == Mode.NULL) {
                return null;
            }
            if (connectorMode == Mode.FAIL) {
                return ConnectorResult.failed("接入失败");
            }
            return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
        }

        @Override
        public TransformResult transform(PipelineExecutionContext context, IngestedPayload ingested) {
            mark(context.executionId(), "transform");
            transformBytes.put(context.executionId(), ingested.rawPayload());
            if (transformMode == Mode.THROW) {
                throw new IllegalStateException("转换异常");
            }
            if (transformMode == Mode.NULL) {
                return null;
            }
            if (transformMode == Mode.FAIL) {
                return TransformResult.failed("解析失败");
            }
            String text = new String(ingested.rawPayload(), StandardCharsets.UTF_8);
            return TransformResult.accepted(new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), text));
        }

        @Override
        public QualityResult check(PipelineExecutionContext context, TransformedPayload transformed) {
            mark(context.executionId(), "quality");
            qualityBytes.put(context.executionId(), transformed.rawPayload());
            qualityText.put(context.executionId(), transformed.structuredText());
            if (qualityMode == Mode.THROW) {
                throw new IllegalStateException("质量检查异常");
            }
            if (qualityMode == Mode.NULL) {
                return null;
            }
            if (qualityMode == Mode.REJECT) {
                return QualityResult.rejected("结构缺少字段");
            }
            if (qualityMode == Mode.INDETERMINATE) {
                return QualityResult.indeterminate("质量无法判断");
            }
            return QualityResult.passed(transformed);
        }

        @Override
        public WriteResult write(PipelineExecutionContext context, TransformedPayload accepted) {
            mark(context.executionId(), "writer");
            writerBytes.put(context.executionId(), accepted.rawPayload());
            writerText.put(context.executionId(), accepted.structuredText());
            writerSource.put(context.executionId(), accepted.sourceName());
            if (writerMode == Mode.NULL) {
                return null;
            }
            if (writerMode == Mode.FAIL) {
                return WriteResult.failed("写入失败");
            }
            if (writerMode == Mode.THROW) {
                throw new IllegalStateException("写入异常");
            }
            return WriteResult.accepted("memory:" + context.executionId());
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("并行阶段没有同时进入");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("并行等待被中断", exception);
            }
        }
    }
}
