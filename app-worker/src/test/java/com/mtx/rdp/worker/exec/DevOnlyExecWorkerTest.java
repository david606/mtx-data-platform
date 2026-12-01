package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCompletion;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrity;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrityReader;
import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DevOnlyExecWorkerTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    private static final byte[] BODY = new byte[] {1, 2, 3, 4};

    @Test
    void readFailureDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any()))
                .thenReturn(DevOnlyRawPayloadIntegrity.unreadable("按引用读取失败"));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.READ_FAILED, result.kind());
        assertFalse(result.pipelineInvoked());
        assertEquals(0, calls.get());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(ExecTaskStatus.FAILED, completion.status());
        assertEquals(DevOnlyExecWorker.PAYLOAD_READ, completion.failureCategory());
        assertNull(completion.pipelineOutcome());
    }

    @Test
    void digestMismatchDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(DevOnlyRawPayloadIntegrity.present(
                BODY, 1L, new byte[PayloadDigestExpectation.SHA256_LENGTH]));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.DIGEST_FAILED, result.kind());
        assertEquals(0, calls.get());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(DevOnlyExecWorker.PAYLOAD_DIGEST, completion.failureCategory());
        assertNull(completion.pipelineOutcome());
        assertEquals(BODY.length, completion.payloadLength());
    }

    @Test
    void pipelineFailureRecordsActualOutcome() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.WRITER_FAILED);
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.PIPELINE_FAILED, result.kind());
        assertTrue(result.anotherClaimPermitted());
        assertEquals(PipelineOutcome.WRITER_FAILED, result.pipelineOutcome());
        assertEquals(1, calls.get());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(PipelineOutcome.WRITER_FAILED.name(), completion.failureCategory());
        assertEquals(PipelineOutcome.WRITER_FAILED.name(), completion.pipelineOutcome());
    }

    @Test
    void pipelineSuccessRecordsSucceeded() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.PIPELINE_SUCCEEDED, result.kind());
        assertTrue(result.anotherClaimPermitted());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(ExecTaskStatus.SUCCEEDED, completion.status());
        assertEquals(PipelineOutcome.SUCCEEDED.name(), completion.pipelineOutcome());
        assertNull(completion.failureCategory());
        assertEquals(1, calls.get());
    }

    @Test
    void claimCommitUnknownSkipsPipelineAndClosesConnection() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        org.mockito.Mockito.doReturn(new ExecClaimResult.CommitUnknown("领取提交结果未知", false))
                .when(harness.tasks).claim(anyString(), any());

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.CLAIM_COMMIT_UNKNOWN, result.kind());
        assertFalse(result.anotherClaimPermitted());
        assertFalse(result.pipelineInvoked());
        assertEquals(0, calls.get());
        verify(harness.payloads, never()).readIntegrity(any());
        verify(harness.tasks, never()).complete(any());
        verify(harness.tasks).discardConnection();
    }

    @Test
    void eachWorkerInstanceGetsANewId() {
        Harness first = harness(new AtomicInteger(), PipelineOutcome.SUCCEEDED);
        Harness second = harness(new AtomicInteger(), PipelineOutcome.SUCCEEDED);

        assertNotEquals(first.worker.workerId().text(), second.worker.workerId().text());
    }

    @Test
    void stoppedWorkerDoesNotClaim() {
        Harness harness = harness(new AtomicInteger(), PipelineOutcome.SUCCEEDED);
        harness.worker.stop();

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.STOPPED, result.kind());
        assertFalse(result.anotherClaimPermitted());
        verify(harness.tasks, never()).claim(anyString(), any());
    }

    @Test
    void workerIsNotASpringBean() {
        assertEquals(0, DevOnlyExecWorker.class.getAnnotations().length);
        assertEquals(0, DevOnlyExecLaunchGuard.class.getAnnotations().length);
        assertEquals(0, DevOnlyExecEntry.class.getAnnotations().length);
    }

    @Test
    void rejectedLaunchDoesNotClaim() {
        Harness harness = harness(new AtomicInteger(), PipelineOutcome.SUCCEEDED);

        DevOnlyExecRunResult disabled = DevOnlyExecEntry.runOnce(
                false, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", harness.worker);
        DevOnlyExecRunResult company = DevOnlyExecEntry.runOnce(
                true, "COMPANY", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", harness.worker);

        assertEquals(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, disabled.kind());
        assertEquals(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, company.kind());
        assertFalse(disabled.pipelineInvoked());
        verify(harness.tasks, never()).claim(anyString(), any());
    }

    @Test
    void allowedLaunchCanClaim() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.PIPELINE_SUCCEEDED, result.kind());
        verify(harness.tasks, times(1)).claim(anyString(), any());
        verify(harness.payloads, times(1)).readIntegrity(any());
    }

    @Test
    void missingLengthDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any()))
                .thenReturn(DevOnlyRawPayloadIntegrity.present(BODY, null, PayloadSha256.digest(BODY)));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.DIGEST_FAILED, result.kind());
        assertEquals(0, calls.get());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(DevOnlyExecWorker.PAYLOAD_DIGEST, completion.failureCategory());
        assertEquals("预期长度缺失", completion.failureDetail());
        assertNull(completion.payloadSha256());
        verify(harness.payloads, times(1)).readIntegrity(any());
    }

    @Test
    void missingSha256DoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any()))
                .thenReturn(DevOnlyRawPayloadIntegrity.present(BODY, (long) BODY.length, null));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.DIGEST_FAILED, result.kind());
        assertEquals(0, calls.get());
        assertEquals("预期摘要缺失", completion(harness.tasks).failureDetail());
    }

    @Test
    void absentPayloadDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(DevOnlyRawPayloadIntegrity.absent());

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.READ_FAILED, result.kind());
        assertEquals(0, calls.get());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(DevOnlyExecWorker.PAYLOAD_READ, completion.failureCategory());
        assertEquals("原文不存在", completion.failureDetail());
    }

    @Test
    void unreadablePayloadDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(DevOnlyRawPayloadIntegrity.unreadable("正文无法读取"));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.READ_FAILED, result.kind());
        assertEquals(0, calls.get());
        assertEquals("正文无法读取", completion(harness.tasks).failureDetail());
    }

    @Test
    void lengthOutOfRangeDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(DevOnlyRawPayloadIntegrity.present(
                BODY, 4294967295L, PayloadSha256.digest(BODY)));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.DIGEST_FAILED, result.kind());
        assertEquals(0, calls.get());
        assertEquals("预期长度超出可读取范围", completion(harness.tasks).failureDetail());
    }

    @Test
    void sha256MismatchRecordsActualDigestNotStoredDigest() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        byte[] stored = new byte[PayloadDigestExpectation.SHA256_LENGTH];
        stored[0] = 7;
        when(harness.payloads.readIntegrity(any())).thenReturn(
                DevOnlyRawPayloadIntegrity.present(BODY, (long) BODY.length, stored));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.DIGEST_FAILED, result.kind());
        assertEquals(0, calls.get());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals("读回摘要不一致", completion.failureDetail());
        assertArrayEquals(PayloadSha256.digest(BODY), completion.payloadSha256());
        assertFalse(Arrays.equals(stored, completion.payloadSha256()));
        verify(harness.tasks, never()).readSnapshot(anyString());
    }

    @Test
    void emptyPayloadWithStandardDigestCallsPipelineOnce() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        byte[] empty = new byte[0];
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(empty));

        DevOnlyExecRunResult result = run(harness);

        assertTrue(result.pipelineInvoked());
        assertEquals(PipelineOutcome.INPUT_REJECTED, result.pipelineOutcome());
        ExecCompletion completion = completion(harness.tasks);
        assertEquals(PipelineOutcome.INPUT_REJECTED.name(), completion.failureCategory());
        assertArrayEquals(PayloadSha256.digest(empty), completion.payloadSha256());
        assertEquals(0, completion.payloadLength());
        verify(harness.payloads, times(1)).readIntegrity(any());
    }

    @Test
    void oldRowWithoutDigestDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any()))
                .thenReturn(DevOnlyRawPayloadIntegrity.present(BODY, null, null));

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.DIGEST_FAILED, result.kind());
        assertEquals(0, calls.get());
        verify(harness.payloads, times(1)).readIntegrity(any());
        verify(harness.tasks, never()).readSnapshot(anyString());
    }

    @Test
    void sameReferenceIsCheckedFromEachSingleRead() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));

        run(harness);
        run(harness);

        assertEquals(2, calls.get());
        verify(harness.payloads, times(2)).readIntegrity(any());
        verify(harness.tasks, never()).readSnapshot(anyString());
    }

    @Test
    void invalidReadDoesNotCallPipeline() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(null);

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.READ_FAILED, result.kind());
        assertEquals(0, calls.get());
        assertNull(completion(harness.tasks).pipelineOutcome());
    }

    @Test
    void completeCommitUnknownDoesNotRepeatPipelineOrUpdate() {
        AtomicInteger calls = new AtomicInteger();
        Harness harness = harness(calls, PipelineOutcome.SUCCEEDED);
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));
        org.mockito.Mockito.doReturn(new ExecCompleteResult.CommitUnknown("完成提交结果未知", false))
                .when(harness.tasks).complete(any());

        DevOnlyExecRunResult result = run(harness);

        assertEquals(DevOnlyExecRunResult.Kind.COMPLETE_COMMIT_UNKNOWN, result.kind());
        assertEquals(PipelineOutcome.SUCCEEDED, result.pipelineOutcome());
        assertEquals(1, calls.get());
        verify(harness.tasks, times(1)).complete(any());
        verify(harness.tasks).discardConnection();
    }

    private static ExecCompletion completion(DevOnlyExecTaskStore tasks) {
        ArgumentCaptor<ExecCompletion> captor = ArgumentCaptor.forClass(ExecCompletion.class);
        verify(tasks).complete(captor.capture());
        return captor.getValue();
    }

    private static DevOnlyRawPayloadIntegrity matching(byte[] body) {
        return DevOnlyRawPayloadIntegrity.present(body, (long) body.length, PayloadSha256.digest(body));
    }

    private static DevOnlyExecRunResult run(Harness harness) {
        return DevOnlyExecEntry.runOnce(
                true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", harness.worker);
    }

    private static Harness harness(AtomicInteger calls, PipelineOutcome outcome) {
        DevOnlyExecTaskStore tasks = org.mockito.Mockito.mock(DevOnlyExecTaskStore.class);
        DevOnlyRawPayloadIntegrityReader payloads = org.mockito.Mockito.mock(DevOnlyRawPayloadIntegrityReader.class);
        RawPayloadRef taskId = RawPayloadRef.generate();
        RawPayloadRef attemptId = RawPayloadRef.generate();
        RawPayloadRef reference = RawPayloadRef.generate();
        when(tasks.claim(anyString(), any())).thenAnswer(invocation -> new ExecClaimResult.Claimed(
                taskId, attemptId, reference, invocation.getArgument(0), true));
        when(tasks.complete(any())).thenReturn(new ExecCompleteResult.Completed(true));
        when(tasks.executionConnection()).thenReturn(DevOnlyJdbcConnectionDouble.open(
                "jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only"));
        Harness harness = new Harness(tasks, payloads, new SinglePassPipeline(
                (context, input) -> {
                    calls.incrementAndGet();
                    if (outcome == PipelineOutcome.WRITER_FAILED) {
                        return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
                    }
                    return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
                },
                (context, ingested) -> TransformResult.accepted(
                        new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), "text")),
                (context, transformed) -> QualityResult.passed(transformed),
                (context, accepted) -> outcome == PipelineOutcome.WRITER_FAILED
                        ? WriteResult.failed("写入失败")
                        : WriteResult.accepted("ok")),
                Clock.fixed(NOW, ZoneOffset.UTC));
        harness.worker = new DevOnlyExecWorker(
                tasks, payloads, harness.pipeline, "dev-only-exec", harness.clock);
        return harness;
    }

    private static final class Harness {
        private final DevOnlyExecTaskStore tasks;
        private final DevOnlyRawPayloadIntegrityReader payloads;
        private final SinglePassPipeline pipeline;
        private final Clock clock;
        private DevOnlyExecWorker worker;

        private Harness(
                DevOnlyExecTaskStore tasks,
                DevOnlyRawPayloadIntegrityReader payloads,
                SinglePassPipeline pipeline,
                Clock clock) {
            this.tasks = tasks;
            this.payloads = payloads;
            this.pipeline = pipeline;
            this.clock = clock;
        }
    }
}
