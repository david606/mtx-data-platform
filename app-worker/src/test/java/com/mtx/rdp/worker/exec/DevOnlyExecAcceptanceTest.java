package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCreateResult;
import com.mtx.rdp.core.exec.ExecTaskDraft;
import com.mtx.rdp.core.exec.ExecTaskIdentity;
import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import com.mtx.rdp.core.payload.RawPayloadStore;
import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.writer.exec.DevOnlyExecRead;
import com.mtx.rdp.writer.exec.DevOnlyExecSnapshot;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrity;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrityReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DevOnlyExecAcceptanceTest {

    private static final String KEY = "dev-only-accept-b56abb5-20261130-01";

    private static final String TYPE = "sync";

    private static final byte[] BODY = new byte[] {1, 2, 3, 4};

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    @Test
    void disabledAcceptanceDoesNotTouchStores() {
        Session session = session();

        DevOnlyExecAcceptanceReport report = run(session, false, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.DISABLED, report.stage());
        assertFalse(report.pipelineInvoked());
        assertFalse(report.dataDeleted());
        verifyNoInteractions(session.tasks);
        verifyNoInteractions(session.payloads);
        verifyNoInteractions(session.integrity);
    }

    @Test
    void wrongPlacementOrCatalogIsRejected() {
        Session company = session();
        DevOnlyExecAcceptanceReport placement = run(company, true, "COMPANY", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);
        assertEquals(DevOnlyExecAcceptanceReport.Stage.REJECTED, placement.stage());
        verifyNoInteractions(company.tasks);
        verifyNoInteractions(company.payloads);
        verifyNoInteractions(company.integrity);

        Session other = session();
        when(other.tasks.executionConnection()).thenReturn(DevOnlyJdbcConnectionDouble.open(
                "jdbc:mysql://127.0.0.1:3306/other", "other", false, false, false, false));
        DevOnlyExecAcceptanceReport catalog = run(other, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.REJECTED, catalog.stage());
        assertEquals("数据库不是 mtx_rdp_dev_only", catalog.detail());
        verify(other.tasks, never()).readSnapshot(anyString());
        verify(other.tasks, never()).create(any(), any());
        verifyNoInteractions(other.payloads);
        verifyNoInteractions(other.integrity);
    }

    @Test
    void mismatchedPayloadStopsBeforeTaskCreate() {
        Session session = session();
        when(session.payloads.read(session.reference)).thenReturn(RawPayloadReadResult.found(new byte[] {9, 9, 9, 9}));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("读回字节不一致", report.detail());
        assertFalse(report.pipelineInvoked());
        assertFalse(report.dataDeleted());
        verify(session.tasks, never()).create(any(), any());
        verify(session.tasks, never()).claim(anyString(), any(), anyString());
        assertEquals(0, session.calls.get());
    }

    @Test
    void storedLengthMismatchStopsBeforeTaskCreate() {
        Session session = session();
        when(session.integrity.readIntegrity(session.reference)).thenReturn(DevOnlyRawPayloadIntegrity.present(
                BODY, 9L, PayloadSha256.digest(BODY)));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("读回长度与调用方原文不一致", report.detail());
        assertFalse(report.pipelineInvoked());
        verify(session.tasks, never()).create(any(), any());
        verify(session.integrity, times(1)).readIntegrity(session.reference);
        assertEquals(0, session.calls.get());
    }

    @Test
    void storedSha256MismatchStopsBeforeTaskCreate() {
        Session session = session();
        byte[] wrong = new byte[PayloadDigestExpectation.SHA256_LENGTH];
        when(session.integrity.readIntegrity(session.reference)).thenReturn(
                DevOnlyRawPayloadIntegrity.present(BODY, (long) BODY.length, wrong));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("读回摘要与调用方原文不一致", report.detail());
        verify(session.tasks, never()).create(any(), any());
        verify(session.integrity, times(1)).readIntegrity(session.reference);
    }

    @Test
    void digestMismatchDoesNotCallPipeline() {
        Session session = session();
        byte[] wrong = new byte[] {9};
        when(session.integrity.readIntegrity(session.reference)).thenReturn(
                matching(BODY),
                DevOnlyRawPayloadIntegrity.present(wrong, (long) BODY.length, PayloadSha256.digest(BODY)));
        observe(session, current -> failed(current, DevOnlyExecWorker.PAYLOAD_DIGEST, null, wrong));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.OBSERVED, report.stage());
        assertFalse(report.pipelineInvoked());
        assertEquals(DevOnlyExecWorker.PAYLOAD_DIGEST, report.observedFailureCategory());
        assertEquals(0, session.calls.get());
        verify(session.tasks, never()).claim(anyString(), any());
        verify(session.tasks).claim(anyString(), any(), eq(KEY));
    }

    @Test
    void sameParametersMustReturnExistingBeforeClaim() {
        Session session = session();
        when(session.tasks.create(any(), any())).thenReturn(
                created(session),
                new ExecCreateResult.Created(identity(session), true));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("相同参数没有返回已有任务", report.detail());
        verify(session.tasks, times(2)).create(any(), any());
        verify(session.tasks, never()).claim(anyString(), any(), anyString());
        assertEquals(0, session.calls.get());
    }

    @Test
    void differentParametersMustConflictBeforeClaim() {
        Session session = session();
        when(session.tasks.create(any(), any())).thenReturn(
                created(session),
                new ExecCreateResult.Existing(identity(session), true),
                new ExecCreateResult.Created(identity(session), true));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("不同参数没有返回冲突", report.detail());
        ArgumentCaptor<ExecTaskDraft> drafts = ArgumentCaptor.forClass(ExecTaskDraft.class);
        verify(session.tasks, times(3)).create(drafts.capture(), any());
        assertEquals(KEY, drafts.getAllValues().get(2).requestKey());
        assertEquals(TYPE, drafts.getAllValues().get(0).taskType());
        assertEquals("dev-only-accept-conflict", drafts.getAllValues().get(2).taskType());
        verify(session.tasks, never()).claim(anyString(), any(), anyString());
    }

    @Test
    void successfulRunMatchesSucceededObservation() {
        Session session = session();
        observe(session, DevOnlyExecAcceptanceTest::succeeded);

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.VERIFIED, report.stage());
        assertTrue(report.pipelineInvoked());
        assertEquals(PipelineOutcome.SUCCEEDED, report.pipelineOutcome());
        assertEquals("SUCCEEDED", report.observedStatus());
        assertEquals(BODY.length, report.observedLength());
        assertArrayEquals(PayloadSha256.digest(BODY), report.observedSha256());
        assertFalse(report.dataDeleted());
        assertEquals(1, session.calls.get());
        verify(session.integrity, times(2)).readIntegrity(session.reference);
        ArgumentCaptor<ExecTaskDraft> drafts = ArgumentCaptor.forClass(ExecTaskDraft.class);
        verify(session.tasks, times(3)).create(drafts.capture(), any());
        assertEquals(drafts.getAllValues().get(0).taskType(), drafts.getAllValues().get(1).taskType());
        assertEquals(drafts.getAllValues().get(0).rawPayloadRef(), drafts.getAllValues().get(1).rawPayloadRef());
        assertEquals(KEY, drafts.getAllValues().get(2).requestKey());
        verify(session.tasks, never()).claim(anyString(), any());
        verify(session.tasks).claim(anyString(), any(), eq(KEY));
        verify(session.tasks, never()).discardConnection();
    }

    @Test
    void pipelineFailureIsRecorded() {
        Session session = session();
        observe(session, current -> failed(
                current, PipelineOutcome.WRITER_FAILED.name(), PipelineOutcome.WRITER_FAILED.name(), BODY));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.WRITER_FAILED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.OBSERVED, report.stage());
        assertTrue(report.pipelineInvoked());
        assertEquals(PipelineOutcome.WRITER_FAILED, report.pipelineOutcome());
        assertEquals(PipelineOutcome.WRITER_FAILED.name(), report.observedPipelineOutcome());
        assertEquals(1, session.calls.get());
        assertFalse(report.dataDeleted());
    }

    @Test
    void claimCommitUnknownDoesNotCallPipeline() {
        Session session = session();
        doReturn(new ExecClaimResult.CommitUnknown("领取提交结果未知", false))
                .when(session.tasks).claim(anyString(), any(), eq(KEY));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("领取提交结果未知", report.detail());
        assertFalse(report.pipelineInvoked());
        assertFalse(report.connectionReusable());
        assertEquals(0, session.calls.get());
        verify(session.tasks, times(1)).claim(anyString(), any(), eq(KEY));
        verify(session.tasks, never()).complete(any());
        verify(session.tasks, times(1)).readSnapshot(KEY);
        verify(session.tasks).discardConnection();
        assertFalse(report.dataDeleted());
    }

    @Test
    void completeCommitUnknownDoesNotRetry() {
        Session session = session();
        doReturn(new ExecCompleteResult.CommitUnknown("完成提交结果未知", false))
                .when(session.tasks).complete(any());

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("完成提交结果未知", report.detail());
        assertTrue(report.pipelineInvoked());
        assertEquals(PipelineOutcome.SUCCEEDED, report.pipelineOutcome());
        assertFalse(report.connectionReusable());
        assertEquals(1, session.calls.get());
        verify(session.tasks, times(1)).complete(any());
        verify(session.tasks, times(1)).claim(anyString(), any(), eq(KEY));
        verify(session.tasks, times(1)).readSnapshot(KEY);
        verify(session.tasks).discardConnection();
        assertFalse(report.dataDeleted());
    }

    @Test
    void existingRequestKeyStopsWithoutReuse() {
        Session session = session();
        when(session.tasks.readSnapshot(KEY)).thenReturn(new DevOnlyExecRead.Ready(succeeded(session), true));

        DevOnlyExecAcceptanceReport report = run(session, true, "LOCAL", "mtx_rdp_dev_only", PipelineOutcome.SUCCEEDED);

        assertEquals(DevOnlyExecAcceptanceReport.Stage.STOPPED, report.stage());
        assertEquals("请求键已存在，不覆盖也不复用", report.detail());
        verify(session.payloads, never()).save(any());
        verify(session.tasks, never()).create(any(), any());
        verify(session.tasks, never()).claim(anyString(), any(), anyString());
        assertFalse(report.dataDeleted());
    }

    @Test
    void settingsStayClosedUnlessExplicitlyEnabled() {
        assertThrows(IllegalArgumentException.class, () -> DevOnlyExecAcceptanceSettings.from(Map.of()));
        Map<String, String> environment = new HashMap<>();
        environment.put(DevOnlyExecAcceptanceSettings.ENABLED, "true");
        environment.put(DevOnlyExecAcceptanceSettings.PLACEMENT, "LOCAL");
        environment.put(DevOnlyExecAcceptanceSettings.SCOPE, "DEV_ONLY");
        environment.put("MTX_RDP_DEV_MYSQL_HOST", "127.0.0.1");
        environment.put("MTX_RDP_DEV_MYSQL_PORT", "3306");
        environment.put("MTX_RDP_DEV_MYSQL_DATABASE", "mtx_rdp_dev_only");
        environment.put("MTX_RDP_DEV_MYSQL_USER", "mtx_rdp_dev");
        environment.put("MTX_RDP_DEV_MYSQL_PASSWORD", "test-password");
        environment.put(DevOnlyExecAcceptanceSettings.REQUEST_KEY, KEY);
        environment.put(DevOnlyExecAcceptanceSettings.TASK_TYPE, TYPE);
        environment.put(DevOnlyExecAcceptanceSettings.PAYLOAD, "abc");

        DevOnlyExecAcceptanceSettings settings = DevOnlyExecAcceptanceSettings.from(environment);

        assertEquals(KEY, settings.requestKey());
        assertArrayEquals("abc".getBytes(StandardCharsets.UTF_8), settings.payload());
        assertFalse(settings.toString().contains("test-password"));
        environment.put("MTX_RDP_DEV_MYSQL_PORT", "3307");
        assertThrows(IllegalArgumentException.class, () -> DevOnlyExecAcceptanceSettings.from(environment));
        environment.put("MTX_RDP_DEV_MYSQL_PORT", "3306");
        environment.put("MTX_RDP_DEV_MYSQL_DATABASE", "other");
        assertThrows(IllegalArgumentException.class, () -> DevOnlyExecAcceptanceSettings.from(environment));
    }

    @Test
    void acceptanceIsNotASpringBean() {
        assertEquals(0, DevOnlyExecAcceptance.class.getAnnotations().length);
        assertEquals(0, DevOnlyExecAcceptanceMain.class.getAnnotations().length);
        assertEquals(0, DevOnlyExecAcceptanceSettings.class.getAnnotations().length);
    }

    private static DevOnlyExecAcceptanceReport run(
            Session session, boolean enabled, String placement, String database, PipelineOutcome outcome) {
        return new DevOnlyExecAcceptance().run(new DevOnlyExecAcceptance.Command(
                enabled,
                placement,
                "DEV_ONLY",
                "127.0.0.1",
                3306,
                database,
                KEY,
                TYPE,
                BODY,
                session.tasks,
                session.payloads,
                session.integrity,
                pipeline(session.calls, outcome),
                Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    private static void observe(Session session, Function<Session, DevOnlyExecSnapshot> snapshot) {
        AtomicInteger reads = new AtomicInteger();
        when(session.tasks.readSnapshot(KEY)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 1) {
                return new DevOnlyExecRead.Missing(true);
            }
            return new DevOnlyExecRead.Ready(snapshot.apply(session), true);
        });
    }

    private static DevOnlyExecSnapshot succeeded(Session session) {
        return snapshot(session, "SUCCEEDED", null, "SUCCEEDED", BODY);
    }

    private static DevOnlyExecSnapshot failed(Session session, String category, String pipelineOutcome, byte[] body) {
        return snapshot(session, "FAILED", category, pipelineOutcome, body);
    }

    private static DevOnlyExecSnapshot snapshot(
            Session session, String status, String category, String pipelineOutcome, byte[] body) {
        String workerId = session.workerId.get() == null ? "pending-worker" : session.workerId.get();
        return new DevOnlyExecSnapshot(
                session.taskId,
                status,
                workerId,
                category,
                category == null ? null : "detail",
                status,
                category,
                pipelineOutcome,
                pipelineOutcome == null && category != null && DevOnlyExecWorker.PAYLOAD_READ.equals(category)
                        ? null
                        : body.length,
                pipelineOutcome == null && category != null && DevOnlyExecWorker.PAYLOAD_READ.equals(category)
                        ? null
                        : PayloadSha256.digest(body),
                true);
    }

    private static ExecCreateResult.Created created(Session session) {
        return new ExecCreateResult.Created(identity(session), true);
    }

    private static ExecTaskIdentity identity(Session session) {
        return new ExecTaskIdentity(session.taskId, KEY, TYPE, session.reference);
    }

    private static SinglePassPipeline pipeline(AtomicInteger calls, PipelineOutcome outcome) {
        return new SinglePassPipeline(
                (context, input) -> {
                    calls.incrementAndGet();
                    return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
                },
                (context, ingested) -> TransformResult.accepted(
                        new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), "text")),
                (context, transformed) -> QualityResult.passed(transformed),
                (context, accepted) -> outcome == PipelineOutcome.WRITER_FAILED
                        ? WriteResult.failed("写入失败")
                        : WriteResult.accepted("ok"));
    }

    private static Session session() {
        DevOnlyExecTaskStore tasks = org.mockito.Mockito.mock(DevOnlyExecTaskStore.class);
        RawPayloadStore payloads = org.mockito.Mockito.mock(RawPayloadStore.class);
        DevOnlyRawPayloadIntegrityReader integrity = org.mockito.Mockito.mock(DevOnlyRawPayloadIntegrityReader.class);
        Session session = new Session(tasks, payloads, integrity, RawPayloadRef.generate(), RawPayloadRef.generate());
        when(tasks.executionConnection()).thenReturn(DevOnlyJdbcConnectionDouble.open(
                "jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only"));
        when(tasks.readSnapshot(KEY)).thenReturn(new DevOnlyExecRead.Missing(true));
        when(tasks.claim(anyString(), any())).thenThrow(new IllegalStateException("扫描了其他任务"));
        when(tasks.create(any(), any())).thenReturn(
                created(session),
                new ExecCreateResult.Existing(identity(session), true),
                new ExecCreateResult.Conflict(KEY, true));
        when(tasks.claim(anyString(), any(), eq(KEY))).thenAnswer(invocation -> {
            session.workerId.set(invocation.getArgument(0));
            return new ExecClaimResult.Claimed(
                    session.taskId, session.attemptId, session.reference, invocation.getArgument(0), true);
        });
        when(tasks.complete(any())).thenReturn(new ExecCompleteResult.Completed(true));
        when(payloads.save(any())).thenReturn(RawPayloadSaveResult.accepted(session.reference));
        when(payloads.read(session.reference)).thenReturn(RawPayloadReadResult.found(BODY));
        when(integrity.readIntegrity(session.reference)).thenReturn(matching(BODY));
        return session;
    }

    private static DevOnlyRawPayloadIntegrity matching(byte[] body) {
        return DevOnlyRawPayloadIntegrity.present(body, (long) body.length, PayloadSha256.digest(body));
    }

    private static final class Session {
        private final DevOnlyExecTaskStore tasks;
        private final RawPayloadStore payloads;
        private final DevOnlyRawPayloadIntegrityReader integrity;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<String> workerId = new AtomicReference<>();
        private final RawPayloadRef reference;
        private final RawPayloadRef taskId;
        private final RawPayloadRef attemptId = RawPayloadRef.generate();

        private Session(
                DevOnlyExecTaskStore tasks,
                RawPayloadStore payloads,
                DevOnlyRawPayloadIntegrityReader integrity,
                RawPayloadRef reference,
                RawPayloadRef taskId) {
            this.tasks = tasks;
            this.payloads = payloads;
            this.integrity = integrity;
            this.reference = reference;
            this.taskId = taskId;
        }
    }
}
