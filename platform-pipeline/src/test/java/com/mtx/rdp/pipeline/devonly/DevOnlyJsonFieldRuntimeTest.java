package com.mtx.rdp.pipeline.devonly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.contract.ContractFamilyId;
import com.mtx.rdp.core.contract.ContractVersionUniquenessResult;
import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.standardization.ContentDigestCalculator;
import com.mtx.rdp.core.standardization.ConversionRuleVersion;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.NormalizationDigestInput;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRuleVersion;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.Presence;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DevOnlyJsonFieldRuntimeTest {

    private static final RawPayloadRef RAW_REF =
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    private static final DevOnlyFieldMapping ITEM = new DevOnlyFieldMapping(
            "item", "ITEM.NAME", "mv-1", true);

    @Test
    void submitClaimAndExecuteMapsField() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        DevOnlyJsonFieldRequest request = request("{\"item\":\"tea\"}", "task-1", List.of(ITEM));

        assertInstanceOf(DevOnlyJsonFieldRuntime.SubmitResult.Accepted.class, runtime.submit(request, uniqueSnapshot()));
        assertEquals(ExecTaskStatus.PENDING, runtime.find("task-1").orElseThrow().status());
        assertTrue(runtime.find("task-1").orElseThrow().observationResult().isEmpty());

        DevOnlyJsonFieldRuntime.ClaimResult.Claimed claimed =
                assertInstanceOf(DevOnlyJsonFieldRuntime.ClaimResult.Claimed.class, runtime.claim("worker-1"));
        assertEquals("task-1", claimed.taskId());
        assertEquals(ExecTaskStatus.RUNNING, runtime.find("task-1").orElseThrow().status());
        assertTrue(runtime.find("task-1").orElseThrow().observationResult().isEmpty());

        DevOnlyJsonFieldTaskView completed = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, completed.status());
        assertEquals(Optional.of(Presence.OTHER_TEXT), completed.presence());
        assertEquals(Optional.of(FieldExecutionStatus.MAPPED), completed.fieldExecutionStatus());
        assertEquals(Optional.of("Accepted"), completed.observationResult());
        assertEquals(
                "cv-1",
                runtime.registry().findObservation(observationIdentity()).orElseThrow()
                        .observationIdentity().contractVersionId().value());
        assertEquals(Optional.of("Accepted"), completed.normalizationResult());
        assertTrue(completed.devOnlyPassthroughValue());
        assertEquals(completed, runtime.find("task-1").orElseThrow());
    }

    @Test
    void unmappedFieldDoesNotNormalize() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of()), uniqueSnapshot());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of(FieldExecutionStatus.UNMAPPED), view.fieldExecutionStatus());
        assertEquals(Optional.of("Accepted"), view.observationResult());
        assertTrue(view.normalizationResult().isEmpty());
        assertFalse(view.devOnlyPassthroughValue());
    }

    @Test
    void mappingConflictDoesNotNormalize() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        DevOnlyFieldMapping other = new DevOnlyFieldMapping("item", "ITEM.OTHER", "mv-9", true);
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM, other)), uniqueSnapshot());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of(FieldExecutionStatus.CONFLICT), view.fieldExecutionStatus());
        assertTrue(view.normalizationResult().isEmpty());
    }

    @Test
    void illegalJsonIsRejectedWithoutFailingTheTask() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.submit(request("{", "task-1", List.of(ITEM)), uniqueSnapshot());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("REJECTED"), view.extractionStatus());
        assertEquals(Optional.of("DEV_ONLY 报文不是合法 JSON"), view.rejectionReason());
        assertTrue(view.observationResult().isEmpty());
        assertTrue(view.failureReason().isEmpty());
    }

    @Test
    void observationConflictKeepsFirstNormalization() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        run(runtime, request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)));

        DevOnlyJsonFieldTaskView conflict = run(runtime, request("{\"item\":\"coffee\"}", "task-2", List.of(ITEM)));

        assertEquals(ExecTaskStatus.SUCCEEDED, conflict.status());
        assertEquals(Optional.of("Conflict"), conflict.observationResult());
        assertTrue(conflict.normalizationResult().isEmpty());
        assertEquals(
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("tea"))),
                runtime.registry().findNormalization(normalizationIdentity()).orElseThrow().contentDigest());
    }

    @Test
    void sameIdentityRetryIsExisting() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        run(runtime, request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)));

        DevOnlyJsonFieldTaskView retry = run(runtime, request("{\"item\":\"tea\"}", "task-2", List.of(ITEM)));

        assertEquals(Optional.of("Existing"), retry.observationResult());
        assertEquals(Optional.of("Existing"), retry.normalizationResult());
    }

    @Test
    void executorFailureMarksTaskFailed() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            throw new IllegalStateException("字段处理中断");
        });
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), uniqueSnapshot());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.FAILED, view.status());
        assertEquals(Optional.of("字段处理中断"), view.failureReason());
        assertTrue(view.observationResult().isEmpty());
        assertFalse(ExecTaskStatus.FAILED.canMoveTo(ExecTaskStatus.RUNNING));
    }

    @Test
    void nonDevOnlyRequestCannotEnter() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        DevOnlyJsonFieldRequest request = new DevOnlyJsonFieldRequest(
                false,
                "{\"item\":\"tea\"}".getBytes(StandardCharsets.UTF_8),
                RAW_REF,
                "snap-1",
                InternalContractVersionId.of("caller-supplied"),
                "item",
                List.of(ITEM),
                "task-1",
                OBSERVED_AT);

        DevOnlyJsonFieldRuntime.SubmitResult.Rejected rejected =
                assertInstanceOf(DevOnlyJsonFieldRuntime.SubmitResult.Rejected.class, runtime.submit(request, uniqueSnapshot()));

        assertEquals("只允许 DEV_ONLY 请求", rejected.reason());
        assertTrue(runtime.find("task-1").isEmpty());
        assertInstanceOf(DevOnlyJsonFieldRuntime.ClaimResult.None.class, runtime.claim("worker-1"));
    }

    @Test
    void missingSnapshotIsRejectedBeforeClaim() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();

        DevOnlyJsonFieldRuntime.SubmitResult.Rejected rejected = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SubmitResult.Rejected.class,
                runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), null));

        assertEquals("缺少已固定快照", rejected.reason());
        assertTrue(runtime.find("task-1").isEmpty());
    }

    @Test
    void zeroCandidatesStayUnresolved() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            throw new AssertionError("未解析版本不能提取");
        });
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), snapshot(List.of()));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("UNRESOLVED"), view.extractionStatus());
        assertEquals(Optional.of(ContractVersionUniquenessResult.CONTRACT_VERSION_UNRESOLVED), view.rejectionReason());
        assertTrue(view.fieldExecutionStatus().isEmpty());
        assertTrue(runtime.registry().findObservation(observationIdentity()).isEmpty());
    }

    @Test
    void multipleCandidatesStayUnresolved() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            throw new AssertionError("多个修订不能提取");
        });
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), snapshot(List.of(entry("cv-1"), entry("cv-2"))));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(Optional.of("UNRESOLVED"), view.extractionStatus());
        assertTrue(runtime.registry().findObservation(observationIdentity()).isEmpty());
    }

    @Test
    void fixedSnapshotIgnoresEntriesAddedAfterSubmit() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        List<SnapshotContractVersionEntry> entries = new ArrayList<>();
        entries.add(entry("cv-1"));
        DevOnlyFixedSnapshot snapshot = new DevOnlyFixedSnapshot("snap-1", family(), external(), entries);
        entries.add(entry("cv-2"));
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), snapshot);
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("Accepted"), view.observationResult());
    }

    @Test
    void differentWorkerCannotExecute() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), uniqueSnapshot());
        runtime.claim("worker-1");

        assertThrows(IllegalStateException.class, () -> runtime.execute("task-1", "worker-2"));
        assertEquals(ExecTaskStatus.RUNNING, runtime.find("task-1").orElseThrow().status());
        assertTrue(runtime.registry().findObservation(observationIdentity()).isEmpty());
    }

    @Test
    void failureAfterRegistrationDoesNotReportSuccess() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            new DevOnlyJsonFieldPass().execute(request, registry);
            throw new IllegalStateException("登记后失败");
        });
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), uniqueSnapshot());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.FAILED, view.status());
        assertTrue(view.observationResult().isEmpty());
        assertTrue(runtime.registry().findObservation(observationIdentity()).isPresent());
    }

    @Test
    void objectFieldIsVisibleAsNotScalar() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.submit(request("{\"item\":{\"nested\":1}}", "task-1", List.of(ITEM)), uniqueSnapshot());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("OBJECT"), view.extractionStatus());
        assertTrue(view.rejectionReason().isEmpty());
        assertTrue(runtime.registry().findObservation(observationIdentity()).isEmpty());
    }

    @Test
    void pendingTaskCannotExecute() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.submit(request("{\"item\":\"tea\"}", "task-1", List.of(ITEM)), uniqueSnapshot());

        assertThrows(IllegalStateException.class, () -> runtime.execute("task-1", "worker-1"));
        assertEquals(ExecTaskStatus.PENDING, runtime.find("task-1").orElseThrow().status());
    }

    private static DevOnlyJsonFieldTaskView run(DevOnlyJsonFieldRuntime runtime, DevOnlyJsonFieldRequest request) {
        runtime.submit(request, uniqueSnapshot());
        runtime.claim("worker-1");
        return runtime.execute(request.taskId(), "worker-1");
    }

    private static DevOnlyJsonFieldRequest request(
            String json, String taskId, List<DevOnlyFieldMapping> mappings) {
        return new DevOnlyJsonFieldRequest(
                true,
                json.getBytes(StandardCharsets.UTF_8),
                RAW_REF,
                "snap-1",
                InternalContractVersionId.of("caller-supplied"),
                "item",
                mappings,
                taskId,
                OBSERVED_AT);
    }

    private static DevOnlyFixedSnapshot uniqueSnapshot() {
        return snapshot(List.of(entry("cv-1")));
    }

    private static DevOnlyFixedSnapshot snapshot(List<SnapshotContractVersionEntry> entries) {
        return new DevOnlyFixedSnapshot("snap-1", family(), external(), entries);
    }

    private static SnapshotContractVersionEntry entry(String contractVersionId) {
        return new SnapshotContractVersionEntry("snap-1", contractVersionId, family(), external());
    }

    private static ContractFamilyId family() {
        return ContractFamilyId.of("dev-only-family");
    }

    private static ExternalContractVersion external() {
        return ExternalContractVersion.declared("dev-only-v1");
    }

    private static ObservationIdentity observationIdentity() {
        return new ObservationIdentity(RAW_REF, "snap-1", InternalContractVersionId.of("cv-1"), "item");
    }

    private static NormalizationIdentity normalizationIdentity() {
        return new NormalizationIdentity(
                observationIdentity(),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.unassigned());
    }
}
