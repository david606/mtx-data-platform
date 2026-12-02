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
    void registerLegalSnapshot() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();

        DevOnlyJsonFieldRuntime.SnapshotRegisterResult.Registered registered = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SnapshotRegisterResult.Registered.class,
                runtime.registerSnapshot(snapshot("snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM))));

        DevOnlyFixedSnapshot stored = runtime.findSnapshot("snap-1").orElseThrow();
        assertEquals("snap-1", registered.snapshotId());
        assertEquals("rev-1", registered.snapshotRevision());
        assertEquals(DevOnlySnapshotStatus.REGISTERED, stored.status());
        assertEquals(List.of(ITEM), stored.fieldMappings());
        assertEquals("cv-1", stored.entries().getFirst().contractVersionId());
    }

    @Test
    void publishSnapshot() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.registerSnapshot(snapshot("snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM)));

        DevOnlyJsonFieldRuntime.SnapshotPublishResult.Published published = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SnapshotPublishResult.Published.class,
                runtime.publishSnapshot("snap-1"));

        DevOnlyFixedSnapshot stored = runtime.findSnapshot("snap-1").orElseThrow();
        assertEquals("rev-1", published.snapshotRevision());
        assertEquals(DevOnlySnapshotStatus.PUBLISHED, stored.status());
        assertEquals(List.of(ITEM), stored.fieldMappings());
        DevOnlyJsonFieldRuntime.SnapshotPublishResult.Published again = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SnapshotPublishResult.Published.class,
                runtime.publishSnapshot("snap-1"));
        assertEquals("rev-1", again.snapshotRevision());
        assertEquals(List.of(ITEM), runtime.findSnapshot("snap-1").orElseThrow().fieldMappings());
    }

    @Test
    void unpublishedSnapshotCannotSubmit() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.registerSnapshot(snapshot("snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM)));

        DevOnlyJsonFieldRuntime.SubmitResult.Rejected rejected = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SubmitResult.Rejected.class,
                runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1")));

        assertEquals("只能选择已发布快照", rejected.reason());
        assertTrue(runtime.find("task-1").isEmpty());
    }

    @Test
    void sameSnapshotIdCannotReplacePublished() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        DevOnlyFieldMapping other = new DevOnlyFieldMapping("item", "ITEM.OTHER", "mv-9", true);

        DevOnlyJsonFieldRuntime.SnapshotRegisterResult.Rejected rejected = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SnapshotRegisterResult.Rejected.class,
                runtime.registerSnapshot(snapshot("snap-1", "rev-2", List.of(entry("snap-1", "cv-2")), List.of(other))));

        assertEquals("相同 snapshotId 不能覆盖已有快照", rejected.reason());
        DevOnlyFixedSnapshot stored = runtime.findSnapshot("snap-1").orElseThrow();
        assertEquals("rev-1", stored.snapshotRevision());
        assertEquals(List.of(ITEM), stored.fieldMappings());
        assertEquals("cv-1", stored.entries().getFirst().contractVersionId());
    }

    @Test
    void registrationCopiesCallerCollections() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        List<SnapshotContractVersionEntry> entries = new ArrayList<>();
        entries.add(entry("snap-1", "cv-1"));
        List<DevOnlyFieldMapping> mappings = new ArrayList<>();
        mappings.add(ITEM);
        runtime.registerSnapshot(snapshot("snap-1", "rev-1", entries, mappings));
        entries.clear();
        mappings.add(new DevOnlyFieldMapping("item", "ITEM.OTHER", "mv-9", true));

        DevOnlyFixedSnapshot stored = runtime.findSnapshot("snap-1").orElseThrow();

        assertEquals(1, stored.entries().size());
        assertEquals("cv-1", stored.entries().getFirst().contractVersionId());
        assertEquals(List.of(ITEM), stored.fieldMappings());
    }

    @Test
    void queryResultCannotMutateSnapshot() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        runtime.registerSnapshot(snapshot("snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM)));
        DevOnlyFixedSnapshot queried = runtime.findSnapshot("snap-1").orElseThrow();

        assertThrows(UnsupportedOperationException.class, () -> queried.fieldMappings().add(
                new DevOnlyFieldMapping("item", "ITEM.OTHER", "mv-9", false)));
        assertThrows(UnsupportedOperationException.class, () -> queried.entries().clear());
        assertEquals(List.of(ITEM), runtime.findSnapshot("snap-1").orElseThrow().fieldMappings());
    }

    @Test
    void submitClaimAndExecuteMapsField() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));

        assertInstanceOf(
                DevOnlyJsonFieldRuntime.SubmitResult.Accepted.class,
                runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1")));
        DevOnlyJsonFieldTaskView pending = runtime.find("task-1").orElseThrow();
        assertEquals(ExecTaskStatus.PENDING, pending.status());
        assertEquals("snap-1", pending.snapshotId());
        assertEquals("rev-1", pending.snapshotRevision());
        assertTrue(pending.observationResult().isEmpty());

        DevOnlyJsonFieldRuntime.ClaimResult.Claimed claimed =
                assertInstanceOf(DevOnlyJsonFieldRuntime.ClaimResult.Claimed.class, runtime.claim("worker-1"));
        assertEquals("task-1", claimed.taskId());
        assertEquals(ExecTaskStatus.RUNNING, runtime.find("task-1").orElseThrow().status());

        DevOnlyJsonFieldTaskView completed = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, completed.status());
        assertEquals(Optional.of(Presence.OTHER_TEXT), completed.presence());
        assertEquals(Optional.of(FieldExecutionStatus.MAPPED), completed.fieldExecutionStatus());
        assertEquals(Optional.of("Accepted"), completed.observationResult());
        assertEquals("cv-1", runtime.registry().findObservation(observationIdentity("snap-1")).orElseThrow()
                .observationIdentity().contractVersionId().value());
        assertEquals(Optional.of("Accepted"), completed.normalizationResult());
        assertTrue(completed.devOnlyPassthroughValue());
        assertEquals("rev-1", completed.snapshotRevision());
        assertEquals(completed, runtime.find("task-1").orElseThrow());
    }

    @Test
    void mappingsComeFromSnapshot() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            assertEquals(List.of(ITEM), request.mappings());
            assertEquals("cv-1", request.contractVersionId().value());
            return new DevOnlyJsonFieldPass().execute(request, registry);
        });
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(Optional.of(FieldExecutionStatus.MAPPED), view.fieldExecutionStatus());
    }

    @Test
    void differentSnapshotsUseTheirOwnMappings() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        publish(runtime, "snap-2", "rev-2", List.of(entry("snap-2", "cv-2")), List.of());
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-2", "snap-2"));
        runtime.claim("worker-1");
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView mapped = runtime.execute("task-1", "worker-1");
        DevOnlyJsonFieldTaskView unmapped = runtime.execute("task-2", "worker-1");

        assertEquals(Optional.of(FieldExecutionStatus.MAPPED), mapped.fieldExecutionStatus());
        assertEquals("rev-1", mapped.snapshotRevision());
        assertEquals(Optional.of(FieldExecutionStatus.UNMAPPED), unmapped.fieldExecutionStatus());
        assertEquals("snap-2", unmapped.snapshotId());
        assertEquals("rev-2", unmapped.snapshotRevision());
        assertTrue(runtime.registry().findObservation(observationIdentity("snap-2")).isPresent());
    }

    @Test
    void laterSnapshotDoesNotChangeSubmittedTask() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        publish(runtime, "snap-2", "rev-2", List.of(entry("snap-2", "cv-9")), List.of());
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(Optional.of(FieldExecutionStatus.MAPPED), view.fieldExecutionStatus());
        assertEquals("snap-1", view.snapshotId());
        assertEquals("rev-1", view.snapshotRevision());
        assertEquals("cv-1", runtime.registry().findObservation(observationIdentity("snap-1")).orElseThrow()
                .observationIdentity().contractVersionId().value());
    }

    @Test
    void unmappedFieldDoesNotNormalize() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of());

        DevOnlyJsonFieldTaskView view = run(runtime, "task-1", "{\"item\":\"tea\"}");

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
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM, other));

        DevOnlyJsonFieldTaskView view = run(runtime, "task-1", "{\"item\":\"tea\"}");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of(FieldExecutionStatus.CONFLICT), view.fieldExecutionStatus());
        assertTrue(view.normalizationResult().isEmpty());
    }

    @Test
    void illegalJsonIsRejectedWithoutFailingTheTask() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));

        DevOnlyJsonFieldTaskView view = run(runtime, "task-1", "{");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("REJECTED"), view.extractionStatus());
        assertEquals(Optional.of("DEV_ONLY 报文不是合法 JSON"), view.rejectionReason());
        assertTrue(view.observationResult().isEmpty());
        assertTrue(view.failureReason().isEmpty());
    }

    @Test
    void observationConflictKeepsFirstNormalization() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        run(runtime, "task-1", "{\"item\":\"tea\"}");

        DevOnlyJsonFieldTaskView conflict = run(runtime, "task-2", "{\"item\":\"coffee\"}");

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
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        run(runtime, "task-1", "{\"item\":\"tea\"}");

        DevOnlyJsonFieldTaskView retry = run(runtime, "task-2", "{\"item\":\"tea\"}");

        assertEquals(Optional.of("Existing"), retry.observationResult());
        assertEquals(Optional.of("Existing"), retry.normalizationResult());
        assertEquals("rev-1", retry.snapshotRevision());
    }

    @Test
    void executorFailureMarksTaskFailed() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            throw new IllegalStateException("字段处理中断");
        });
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.FAILED, view.status());
        assertEquals(Optional.of("字段处理中断"), view.failureReason());
        assertTrue(view.observationResult().isEmpty());
        assertEquals("rev-1", view.snapshotRevision());
        assertFalse(ExecTaskStatus.FAILED.canMoveTo(ExecTaskStatus.RUNNING));
    }

    @Test
    void nonDevOnlyRequestCannotEnter() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        DevOnlyJsonTaskSubmission submission = new DevOnlyJsonTaskSubmission(
                false,
                "{\"item\":\"tea\"}".getBytes(StandardCharsets.UTF_8),
                RAW_REF,
                "snap-1",
                "item",
                "task-1",
                OBSERVED_AT);

        DevOnlyJsonFieldRuntime.SubmitResult.Rejected rejected = assertInstanceOf(
                DevOnlyJsonFieldRuntime.SubmitResult.Rejected.class,
                runtime.submit(submission));

        assertEquals("只允许 DEV_ONLY 请求", rejected.reason());
        assertTrue(runtime.find("task-1").isEmpty());
        assertInstanceOf(DevOnlyJsonFieldRuntime.ClaimResult.None.class, runtime.claim("worker-1"));
    }

    @Test
    void zeroCandidatesStayUnresolved() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            throw new AssertionError("未解析版本不能提取");
        });
        publish(runtime, "snap-1", "rev-1", List.of(), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("UNRESOLVED"), view.extractionStatus());
        assertEquals(Optional.of(ContractVersionUniquenessResult.CONTRACT_VERSION_UNRESOLVED), view.rejectionReason());
        assertTrue(view.fieldExecutionStatus().isEmpty());
        assertEquals("rev-1", view.snapshotRevision());
        assertTrue(runtime.registry().findObservation(observationIdentity("snap-1")).isEmpty());
    }

    @Test
    void multipleCandidatesStayUnresolved() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            throw new AssertionError("多个修订不能提取");
        });
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1"), entry("snap-1", "cv-2")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(Optional.of("UNRESOLVED"), view.extractionStatus());
        assertTrue(view.fieldExecutionStatus().isEmpty());
        assertTrue(runtime.registry().findObservation(observationIdentity("snap-1")).isEmpty());
    }

    @Test
    void differentWorkerCannotExecute() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.claim("worker-1");

        assertThrows(IllegalStateException.class, () -> runtime.execute("task-1", "worker-2"));
        assertEquals(ExecTaskStatus.RUNNING, runtime.find("task-1").orElseThrow().status());
        assertTrue(runtime.registry().findObservation(observationIdentity("snap-1")).isEmpty());
    }

    @Test
    void failureAfterRegistrationDoesNotReportSuccess() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime((request, registry) -> {
            new DevOnlyJsonFieldPass().execute(request, registry);
            throw new IllegalStateException("登记后失败");
        });
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));
        runtime.claim("worker-1");

        DevOnlyJsonFieldTaskView view = runtime.execute("task-1", "worker-1");

        assertEquals(ExecTaskStatus.FAILED, view.status());
        assertTrue(view.observationResult().isEmpty());
        assertTrue(runtime.registry().findObservation(observationIdentity("snap-1")).isPresent());
    }

    @Test
    void objectFieldIsVisibleAsNotScalar() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));

        DevOnlyJsonFieldTaskView view = run(runtime, "task-1", "{\"item\":{\"nested\":1}}");

        assertEquals(ExecTaskStatus.SUCCEEDED, view.status());
        assertEquals(Optional.of("OBJECT"), view.extractionStatus());
        assertTrue(view.rejectionReason().isEmpty());
        assertTrue(runtime.registry().findObservation(observationIdentity("snap-1")).isEmpty());
    }

    @Test
    void pendingTaskCannotExecute() {
        DevOnlyJsonFieldRuntime runtime = new DevOnlyJsonFieldRuntime();
        publish(runtime, "snap-1", "rev-1", List.of(entry("snap-1", "cv-1")), List.of(ITEM));
        runtime.submit(submission("{\"item\":\"tea\"}", "task-1", "snap-1"));

        assertThrows(IllegalStateException.class, () -> runtime.execute("task-1", "worker-1"));
        assertEquals(ExecTaskStatus.PENDING, runtime.find("task-1").orElseThrow().status());
    }

    private static void publish(
            DevOnlyJsonFieldRuntime runtime,
            String snapshotId,
            String snapshotRevision,
            List<SnapshotContractVersionEntry> entries,
            List<DevOnlyFieldMapping> mappings) {
        runtime.registerSnapshot(snapshot(snapshotId, snapshotRevision, entries, mappings));
        runtime.publishSnapshot(snapshotId);
    }

    private static DevOnlyJsonFieldTaskView run(DevOnlyJsonFieldRuntime runtime, String taskId, String json) {
        runtime.submit(submission(json, taskId, "snap-1"));
        runtime.claim("worker-1");
        return runtime.execute(taskId, "worker-1");
    }

    private static DevOnlyJsonTaskSubmission submission(String json, String taskId, String snapshotId) {
        return new DevOnlyJsonTaskSubmission(
                true,
                json.getBytes(StandardCharsets.UTF_8),
                RAW_REF,
                snapshotId,
                "item",
                taskId,
                OBSERVED_AT);
    }

    private static DevOnlyFixedSnapshot snapshot(
            String snapshotId,
            String snapshotRevision,
            List<SnapshotContractVersionEntry> entries,
            List<DevOnlyFieldMapping> mappings) {
        return new DevOnlyFixedSnapshot(
                snapshotId,
                family(),
                external(),
                entries,
                mappings,
                DevOnlySnapshotStatus.REGISTERED,
                snapshotRevision);
    }

    private static SnapshotContractVersionEntry entry(String snapshotId, String contractVersionId) {
        return new SnapshotContractVersionEntry(snapshotId, contractVersionId, family(), external());
    }

    private static ContractFamilyId family() {
        return ContractFamilyId.of("dev-only-family");
    }

    private static ExternalContractVersion external() {
        return ExternalContractVersion.declared("dev-only-v1");
    }

    private static ObservationIdentity observationIdentity(String snapshotId) {
        String contractVersionId = "snap-2".equals(snapshotId) ? "cv-2" : "cv-1";
        return new ObservationIdentity(
                RAW_REF, snapshotId, InternalContractVersionId.of(contractVersionId), "item");
    }

    private static NormalizationIdentity normalizationIdentity() {
        return new NormalizationIdentity(
                observationIdentity("snap-1"),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.unassigned());
    }
}
