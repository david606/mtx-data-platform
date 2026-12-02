package com.mtx.rdp.writer.devonly.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.standardization.ContentDigest;
import com.mtx.rdp.core.standardization.ConversionRuleVersion;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.FieldFact;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRuleVersion;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.Presence;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DevOnlyJsonIdentityStoreTest {

    private static final Instant MOMENT = Instant.parse("2026-12-02T12:00:00Z");

    private static final RawPayloadRef RAW = RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    @Test
    void sqlDoesNotUseInsertIgnoreOrExecTables() {
        for (String sql : List.of(
                DevOnlyJsonIdentitySql.INSERT_OBSERVATION,
                DevOnlyJsonIdentitySql.LOCK_OBSERVATION,
                DevOnlyJsonIdentitySql.INSERT_NORMALIZATION,
                DevOnlyJsonIdentitySql.LOCK_NORMALIZATION)) {
            assertTrue(sql.contains("mtx_rdp_dev_only.dev_only_json_"));
            assertFalse(sql.contains("dev_only_exec_"));
            assertFalse(sql.toUpperCase().contains("INSERT IGNORE"));
            assertFalse(sql.stripLeading().toUpperCase().startsWith("UPDATE"));
        }
    }

    @Test
    void firstObservationInsertStaysInOpenExecutionTransaction() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);

        assertInstanceOf(DevOnlyJsonObservationWriteResult.Inserted.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));

        assertEquals(0, script.commits);
        assertEquals(1, script.observations.size());
        assertTrue(script.sql.contains(DevOnlyJsonIdentitySql.INSERT_OBSERVATION));
        assertEquals(0, identityUpdates(script));
    }

    @Test
    void sameObservationStatusAndDigestIsExistingWithoutUpdate() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.Existing.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));

        assertEquals(1, script.observations.size());
        assertEquals(0, identityUpdates(script));
        assertTrue(script.sql.contains(DevOnlyJsonIdentitySql.LOCK_OBSERVATION));
    }

    @Test
    void differentObservationDigestOrStatusIsConflictWithoutUpdate() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.Conflict.class, store.registerObservation(fact("amount", statusMapped(), digest(2))));
        assertInstanceOf(
                DevOnlyJsonObservationWriteResult.Conflict.class,
                store.registerObservation(unmapped("amount", digest(1))));

        assertEquals(1, script.observations.size());
        assertEquals(0, identityUpdates(script));
    }

    @Test
    void normalizationRequiresMappedObservationInTheSameTransaction() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(unmapped("amount", digest(1)));

        DevOnlyJsonNormalizationWriteResult rejected = store.registerNormalization(normalization("amount"), digest(9), "task-1");

        assertInstanceOf(DevOnlyJsonNormalizationWriteResult.Rejected.class, rejected);
        assertEquals(0, script.normalizations.size());
        assertFalse(script.sql.contains(DevOnlyJsonIdentitySql.INSERT_NORMALIZATION));
        assertEquals(0, script.rollbacks);
    }

    @Test
    void missingObservationRejectsNormalization() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);

        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Rejected.class,
                store.registerNormalization(normalization("amount"), digest(9), "task-1"));
        assertEquals(0, script.normalizations.size());
    }

    @Test
    void sameNormalizationDigestIsExistingWithoutUpdate() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        store.registerNormalization(normalization("amount"), digest(9), "task-1");

        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Existing.class,
                store.registerNormalization(normalization("amount"), digest(9), "task-1"));

        assertEquals(1, script.normalizations.size());
        assertEquals(0, identityUpdates(script));
    }

    @Test
    void differentNormalizationDigestIsConflictWithoutUpdate() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        store.registerNormalization(normalization("amount"), digest(9), "task-1");

        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Conflict.class,
                store.registerNormalization(normalization("amount"), digest(8), "task-1"));
        assertEquals(1, script.normalizations.size());
        assertEquals(0, identityUpdates(script));
    }

    @Test
    void differentIdentitiesAreNotMerged() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        store.registerObservation(fact("tax", statusMapped(), digest(1)));
        store.registerNormalization(normalization("amount"), digest(9), "task-1");
        store.registerNormalization(unassignedConversion("amount"), digest(9), "task-1");

        assertEquals(2, script.observations.size());
        assertEquals(2, script.normalizations.size());
    }

    @Test
    void assignedUnassignedAndNotApplicableStayDistinct() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonNormalizationWriteResult.Inserted.class, store.registerNormalization(normalization("amount"), digest(1), "task-1"));
        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Inserted.class,
                store.registerNormalization(unassignedRules("amount"), digest(1), "task-1"));
        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Inserted.class,
                store.registerNormalization(notApplicableConversion("amount"), digest(1), "task-1"));
        assertEquals(3, script.normalizations.size());
    }

    @Test
    void utf8LimitRejectsEachIdentityField() {
        assertLimit(snapshotFact("s".repeat(DevOnlyJsonIdentityCommands.SNAPSHOT_ID_MAX_BYTES + 1)));
        assertLimit(fact("p".repeat(DevOnlyJsonIdentityCommands.FIELD_PATH_MAX_BYTES + 1), statusMapped(), digest(1)));
        assertLimit(versionFact("v".repeat(DevOnlyJsonIdentityCommands.CONTRACT_VERSION_ID_MAX_BYTES + 1)));
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        DevOnlyJsonNormalizationWriteResult result = store.registerNormalization(
                new NormalizationIdentity(
                        identity("amount"),
                        NormalizationRuleVersion.assigned("n".repeat(DevOnlyJsonIdentityCommands.RULE_VERSION_MAX_BYTES + 1)),
                        ConversionRuleVersion.notApplicable()),
                digest(1),
                "task-1");
        DevOnlyJsonNormalizationWriteResult.DefiniteFailure failure =
                assertInstanceOf(DevOnlyJsonNormalizationWriteResult.DefiniteFailure.class, result);
        assertEquals("身份字段超过 UTF-8 字节上限", failure.reason());
        assertEquals(0, script.normalizations.size());
    }

    @Test
    void illegalUtf8IsDistinctFromTooLong() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);

        DevOnlyJsonObservationWriteResult result = store.registerObservation(fact("\uD800", statusMapped(), digest(1)));

        DevOnlyJsonObservationWriteResult.DefiniteFailure failure =
                assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, result);
        assertEquals("身份字段不是合法 UTF-8", failure.reason());
        assertFalse(failure.reason().contains("\uD800"));
        assertEquals(0, script.observations.size());
        assertEquals(1, script.rollbacks);
    }

    @Test
    void contentDigestAcceptsAnyNonEmptyLength() {
        assertThrows(IllegalArgumentException.class, () -> new ContentDigest(new byte[0]));
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);

        assertInstanceOf(DevOnlyJsonObservationWriteResult.Inserted.class, store.registerObservation(fact("one", statusMapped(), digest(1))));
        assertInstanceOf(DevOnlyJsonObservationWriteResult.Inserted.class, store.registerObservation(fact("wide", statusMapped(), new ContentDigest(new byte[40]))));
        assertEquals(2, script.observations.size());
    }

    @Test
    void duplicateKeyReadsBackTheFullIdentity() {
        Script script = new Script();
        script.chainDuplicate = true;
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.Existing.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));
        assertTrue(script.sql.contains(DevOnlyJsonIdentitySql.LOCK_OBSERVATION));
    }

    @Test
    void unrelatedDuplicateKeyIsNotExisting() {
        Script script = new Script();
        script.unrelatedObservationDuplicate = true;
        DevOnlyJsonTaskStore store = locked(script);

        DevOnlyJsonObservationWriteResult result = store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, result);
        assertFalse(result instanceof DevOnlyJsonObservationWriteResult.Existing);
        assertEquals(0, script.observations.size());
        assertEquals(1, script.rollbacks);
    }

    @Test
    void mismatchedIdentityReadIsOrdinaryFailure() {
        Script script = new Script();
        script.tamperObservationRead = true;
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));
        assertEquals(1, script.rollbacks);
    }

    @Test
    void successfulRollbackKeepsLaterCompleteClosed() {
        Script script = new Script();
        script.failNormalizationInsert = true;
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.DefiniteFailure.class,
                store.registerNormalization(normalization("amount"), digest(1), "task-1"));
        assertEquals(1, script.rollbacks);
        assertEquals(1, script.commits);
        assertTrue(script.sql.contains(DevOnlyJsonTaskSql.FAIL_TASK));
        assertInstanceOf(
                DevOnlyJsonCompleteResult.DefiniteFailure.class,
                store.complete("task-1", "worker-1", completion()));
    }

    @Test
    void rollbackFailureClosesConnectionWithoutRestoringAutoCommit() {
        Script script = new Script();
        script.failNormalizationInsert = true;
        script.rollbackFailure = new SQLException("rollback failed");
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        DevOnlyJsonNormalizationWriteResult result = store.registerNormalization(normalization("amount"), digest(1), "task-1");

        assertInstanceOf(DevOnlyJsonNormalizationWriteResult.DefiniteFailure.class, result);
        assertTrue(script.closed);
        assertEquals(0, script.calls.stream().filter("setAutoCommit:true"::equals).count());
        assertEquals(0, script.commits);
        assertFalse(script.sql.contains(DevOnlyJsonTaskSql.FAIL_TASK));
    }

    @Test
    void commitUnknownDoesNotRegisterAgain() {
        Script script = new Script();
        script.commitFailure = new SQLException("commit failed");
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        store.registerNormalization(normalization("amount"), digest(1), "task-1");

        assertInstanceOf(DevOnlyJsonCompleteResult.CommitUnknown.class, store.complete("task-1", "worker-1", completion()));
        assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, store.registerObservation(fact("other", statusMapped(), digest(1))));
        assertEquals(1, script.calls.stream().filter("commit"::equals).count());
    }

    @Test
    void beginFailureDoesNotInsertIdentityRows() {
        Script script = new Script();
        script.failDisableAutoCommit = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonLockResult.DefiniteFailure.class, store.lockForExecute("task-1", "worker-1"));
        assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));
        assertEquals(0, script.sql.stream().filter(sql -> sql.contains("dev_only_json_observation")).count());
        assertEquals(1, script.calls.stream().filter("close"::equals).count());
        assertEquals(0, script.calls.stream().filter("setAutoCommit:true"::equals).count());
    }

    @Test
    void closeFailureKeepsConnectionUnusable() {
        Script script = new Script();
        script.closeFailure = new SQLException("close failed");
        DevOnlyJsonTaskStore store = locked(script);
        store.discardConnection();
        store.discardConnection();

        assertEquals(1, script.calls.stream().filter("close"::equals).count());
        assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));
        assertEquals(0, script.observations.size());
    }

    @Test
    void taskObservationAndNormalizationCommitAtomically() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        store.registerNormalization(normalization("amount"), digest(3), "task-1");

        assertInstanceOf(DevOnlyJsonCompleteResult.Completed.class, store.complete("task-1", "worker-1", completion()));

        assertEquals(1, script.commits);
        assertEquals(0, script.rollbacks);
        int observation = script.sql.indexOf(DevOnlyJsonIdentitySql.INSERT_OBSERVATION);
        int normalization = script.sql.indexOf(DevOnlyJsonIdentitySql.INSERT_NORMALIZATION);
        int complete = script.sql.indexOf(DevOnlyJsonTaskSql.COMPLETE_TASK);
        assertTrue(observation >= 0 && observation < normalization && normalization < complete);
    }

    @Test
    void insertedMappedObservationAllowsNormalization() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        assertInstanceOf(DevOnlyJsonObservationWriteResult.Inserted.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));

        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Inserted.class,
                store.registerNormalization(normalization("amount"), digest(3), "task-1"));
        assertEquals(1, script.normalizations.size());
    }

    @Test
    void existingMappedObservationAllowsNormalization() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.Existing.class, store.registerObservation(fact("amount", statusMapped(), digest(1))));
        assertInstanceOf(
                DevOnlyJsonNormalizationWriteResult.Inserted.class,
                store.registerNormalization(normalization("amount"), digest(3), "task-1"));
    }

    @Test
    void observationConflictBlocksNormalizationEvenWhenHistoryIsMapped() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));
        assertInstanceOf(DevOnlyJsonCompleteResult.Completed.class, store.complete("task-1", "worker-1", completion()));
        assertInstanceOf(DevOnlyJsonLockResult.Locked.class, store.lockForExecute("task-1", "worker-1"));
        assertInstanceOf(DevOnlyJsonObservationWriteResult.Conflict.class, store.registerObservation(fact("amount", statusMapped(), digest(2))));
        int inserts = count(script, DevOnlyJsonIdentitySql.INSERT_NORMALIZATION);

        DevOnlyJsonNormalizationWriteResult rejected = store.registerNormalization(normalization("amount"), digest(3), "task-1");

        assertInstanceOf(DevOnlyJsonNormalizationWriteResult.Rejected.class, rejected);
        assertEquals(inserts, count(script, DevOnlyJsonIdentitySql.INSERT_NORMALIZATION));
        assertEquals(0, script.rollbacks);
    }

    @Test
    void observationTaskIdMustMatchExecution() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);

        DevOnlyJsonObservationWriteResult result =
                store.registerObservation(fact("amount", statusMapped(), digest(1), "task-2"));

        assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, result);
        assertEquals(0, count(script, DevOnlyJsonIdentitySql.INSERT_OBSERVATION));
        assertEquals(0, script.rollbacks);
    }

    @Test
    void normalizationTaskIdMustMatchExecution() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        store.registerObservation(fact("amount", statusMapped(), digest(1)));

        DevOnlyJsonNormalizationWriteResult rejected = store.registerNormalization(normalization("amount"), digest(3), "task-2");

        assertInstanceOf(DevOnlyJsonNormalizationWriteResult.Rejected.class, rejected);
        assertEquals(0, count(script, DevOnlyJsonIdentitySql.INSERT_NORMALIZATION));
        assertEquals(0, script.rollbacks);
    }

    private static int count(Script script, String sql) {
        return (int) script.sql.stream().filter(sql::equals).count();
    }

    private static void assertLimit(FieldFact fact) {
        Script script = new Script();
        DevOnlyJsonTaskStore store = locked(script);
        DevOnlyJsonObservationWriteResult result = store.registerObservation(fact);
        DevOnlyJsonObservationWriteResult.DefiniteFailure failure =
                assertInstanceOf(DevOnlyJsonObservationWriteResult.DefiniteFailure.class, result);
        assertEquals("身份字段超过 UTF-8 字节上限", failure.reason());
        assertEquals(0, script.observations.size());
    }

    private static int identityUpdates(Script script) {
        return (int) script.sql.stream()
                .filter(sql -> sql.startsWith("UPDATE")
                        && (sql.contains("dev_only_json_observation") || sql.contains("dev_only_json_normalization")))
                .count();
    }

    private static DevOnlyJsonTaskStore locked(Script script) {
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));
        assertInstanceOf(DevOnlyJsonLockResult.Locked.class, store.lockForExecute("task-1", "worker-1"));
        return store;
    }

    private static FieldFact fact(String fieldPath, FieldExecutionStatus status, ContentDigest digest) {
        return fact(fieldPath, status, digest, "task-1");
    }

    private static FieldFact fact(String fieldPath, FieldExecutionStatus status, ContentDigest digest, String taskId) {
        Optional<String> mapping = status == FieldExecutionStatus.MAPPED ? Optional.of("mv-1") : Optional.empty();
        Optional<String> proposed = status == FieldExecutionStatus.MAPPED ? Optional.of("ITEM.NAME") : Optional.empty();
        Optional<String> conflict = status == FieldExecutionStatus.CONFLICT ? Optional.of("cd-1") : Optional.empty();
        return new FieldFact(
                identity(fieldPath),
                Optional.of("1"),
                Presence.NUMERIC_TEXT,
                status,
                mapping,
                conflict,
                proposed,
                digest,
                taskId,
                MOMENT);
    }

    private static FieldFact unmapped(String fieldPath, ContentDigest digest) {
        return fact(fieldPath, FieldExecutionStatus.UNMAPPED, digest);
    }

    private static FieldFact snapshotFact(String snapshotId) {
        return new FieldFact(
                new ObservationIdentity(RAW, snapshotId, InternalContractVersionId.of("cv-1"), "amount"),
                Optional.empty(),
                Presence.ABSENT,
                FieldExecutionStatus.UNMAPPED,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                digest(1),
                "task-1",
                MOMENT);
    }

    private static FieldFact versionFact(String contractVersionId) {
        return new FieldFact(
                new ObservationIdentity(RAW, "snap-1", InternalContractVersionId.of(contractVersionId), "amount"),
                Optional.empty(),
                Presence.ABSENT,
                FieldExecutionStatus.UNMAPPED,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                digest(1),
                "task-1",
                MOMENT);
    }

    private static FieldExecutionStatus statusMapped() {
        return FieldExecutionStatus.MAPPED;
    }

    private static ObservationIdentity identity(String fieldPath) {
        return new ObservationIdentity(RAW, "snap-1", InternalContractVersionId.of("cv-1"), fieldPath);
    }

    private static NormalizationIdentity normalization(String fieldPath) {
        return new NormalizationIdentity(
                identity(fieldPath),
                NormalizationRuleVersion.assigned("norm-1"),
                ConversionRuleVersion.assigned("conv-1"));
    }

    private static NormalizationIdentity unassignedConversion(String fieldPath) {
        return new NormalizationIdentity(identity(fieldPath), NormalizationRuleVersion.assigned("norm-1"), ConversionRuleVersion.unassigned());
    }

    private static NormalizationIdentity unassignedRules(String fieldPath) {
        return new NormalizationIdentity(identity(fieldPath), NormalizationRuleVersion.unassigned(), ConversionRuleVersion.unassigned());
    }

    private static NormalizationIdentity notApplicableConversion(String fieldPath) {
        return new NormalizationIdentity(
                identity(fieldPath), NormalizationRuleVersion.unassigned(), ConversionRuleVersion.notApplicable());
    }

    private static ContentDigest digest(int first) {
        return new ContentDigest(new byte[] {(byte) first});
    }

    private static DevOnlyJsonTaskCompletion completion() {
        return new DevOnlyJsonTaskCompletion(
                ExecTaskStatus.SUCCEEDED, MOMENT, Optional.empty(), Optional.empty(), Optional.empty());
    }

    private static Connection connection(Script script) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "getAutoCommit" -> {
                    if (script.failReadAutoCommit) {
                        throw new SQLException("getAutoCommit failed");
                    }
                    yield script.autoCommit;
                }
                case "setAutoCommit" -> {
                    script.calls.add("setAutoCommit:" + args[0]);
                    if (script.failDisableAutoCommit && Boolean.FALSE.equals(args[0])) {
                        throw new SQLException("setAutoCommit false failed");
                    }
                    script.autoCommit = (Boolean) args[0];
                    yield null;
                }
                case "commit" -> {
                    script.calls.add("commit");
                    if (script.commitFailure != null) {
                        throw script.commitFailure;
                    }
                    script.commits++;
                    yield null;
                }
                case "rollback" -> {
                    script.calls.add("rollback");
                    script.rollbacks++;
                    if (script.rollbackFailure != null) {
                        throw script.rollbackFailure;
                    }
                    script.observations.clear();
                    script.normalizations.clear();
                    yield null;
                }
                case "prepareStatement" -> statement(script, (String) args[0]);
                case "close" -> {
                    script.calls.add("close");
                    if (script.closeFailure != null) {
                        throw script.closeFailure;
                    }
                    script.closed = true;
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static PreparedStatement statement(Script script, String sql) {
        script.sql.add(sql);
        Object[] bound = new Object[16];
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "setString", "setBytes", "setTimestamp", "setInt" -> {
                    bound[(Integer) args[0]] = args[1];
                    yield null;
                }
                case "setNull" -> {
                    bound[(Integer) args[0]] = null;
                    yield null;
                }
                case "executeUpdate" -> update(script, sql, bound);
                case "executeQuery" -> query(script, sql, bound);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, handler);
    }

    private static int update(Script script, String sql, Object[] bound) throws SQLException {
        if (sql.equals(DevOnlyJsonIdentitySql.INSERT_OBSERVATION)) {
            if (script.unrelatedObservationDuplicate) {
                throw chainedDuplicate();
            }
            ObservationRow row = observationRow(bound);
            if (script.observations.stream().anyMatch(existing -> existing.sameIdentity(row))) {
                throw script.chainDuplicate ? chainedDuplicate() : duplicateKey();
            }
            script.observations.add(row);
            return 1;
        }
        if (sql.equals(DevOnlyJsonIdentitySql.INSERT_NORMALIZATION)) {
            if (script.failNormalizationInsert) {
                throw new SQLException("insert normalization");
            }
            NormalizationRow row = normalizationRow(bound);
            if (script.normalizations.stream().anyMatch(existing -> existing.sameIdentity(row))) {
                throw duplicateKey();
            }
            script.normalizations.add(row);
            return 1;
        }
        if (sql.equals(DevOnlyJsonTaskSql.COMPLETE_TASK) || sql.equals(DevOnlyJsonTaskSql.FAIL_TASK)) {
            return 1;
        }
        throw new UnsupportedOperationException(sql);
    }

    private static ResultSet query(Script script, String sql, Object[] bound) {
        if (sql.equals(DevOnlyJsonIdentitySql.LOCK_OBSERVATION)) {
            ObservationRow key = new ObservationRow(bytes(bound[1]), bytes(bound[2]), bytes(bound[3]), bytes(bound[4]), "", new byte[0]);
            ObservationRow found = script.observations.stream().filter(row -> row.sameIdentity(key)).findFirst().orElse(null);
            if (found != null && script.tamperObservationRead) {
                found = new ObservationRow(found.ref, found.snapshot, found.contract, new byte[] {9}, found.status, found.digest);
            }
            return observationResult(found);
        }
        if (sql.equals(DevOnlyJsonIdentitySql.LOCK_NORMALIZATION)) {
            NormalizationRow key = normalizationRow(bound);
            NormalizationRow found = script.normalizations.stream().filter(row -> row.sameIdentity(key)).findFirst().orElse(null);
            return normalizationResult(found);
        }
        if (sql.equals(DevOnlyJsonTaskSql.LOCK_RUNNING) || sql.equals(DevOnlyJsonTaskSql.SELECT_CONTRACTS) || sql.equals(DevOnlyJsonTaskSql.SELECT_MAPPINGS)) {
            return taskResult(sql);
        }
        throw new UnsupportedOperationException(sql);
    }

    private static ResultSet observationResult(ObservationRow row) {
        int[] left = new int[] {row == null ? 0 : 1};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> left[0]-- > 0;
                case "getBytes" -> switch ((Integer) args[0]) {
                    case 1 -> row.ref;
                    case 2 -> row.snapshot;
                    case 3 -> row.contract;
                    case 4 -> row.fieldPath;
                    case 6 -> row.digest;
                    default -> throw new UnsupportedOperationException();
                };
                case "getString" -> row.status;
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static ResultSet normalizationResult(NormalizationRow row) {
        int[] left = new int[] {row == null ? 0 : 1};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> left[0]-- > 0;
                case "getBytes" -> switch ((Integer) args[0]) {
                    case 1 -> row.ref;
                    case 2 -> row.snapshot;
                    case 3 -> row.contract;
                    case 4 -> row.fieldPath;
                    case 6 -> row.normalizationVersion;
                    case 8 -> row.conversionVersion;
                    case 9 -> row.digest;
                    default -> throw new UnsupportedOperationException();
                };
                case "getString" -> (Integer) args[0] == 5 ? row.normalizationStatus : row.conversionStatus;
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static ResultSet taskResult(String sql) {
        int[] left = new int[] {1};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> left[0]-- > 0;
                case "getString" -> taskText(sql, (Integer) args[0]);
                case "getInt" -> sql.equals(DevOnlyJsonTaskSql.SELECT_CONTRACTS) && (Integer) args[0] == 4 ? 0 : 1;
                case "getBytes" -> RAW.toBytes();
                case "getTimestamp" -> Timestamp.from(MOMENT);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static String taskText(String sql, int column) {
        if (sql.equals(DevOnlyJsonTaskSql.SELECT_MAPPINGS)) {
            return switch (column) {
                case 1 -> "amount";
                case 2 -> "ITEM.NAME";
                case 3 -> "mv-1";
                default -> throw new UnsupportedOperationException();
            };
        }
        if (sql.equals(DevOnlyJsonTaskSql.SELECT_CONTRACTS)) {
            return switch (column) {
                case 1 -> "snap-1";
                case 2 -> "cv-1";
                case 3 -> "dev-only-family";
                default -> "dev-only-v1";
            };
        }
        return switch (column) {
            case 1 -> "task-1";
            case 5 -> "amount";
            case 7 -> "RUNNING";
            case 8 -> "worker-1";
            case 12 -> "snap-1";
            case 13 -> "rev-1";
            case 14 -> "dev-only-family";
            default -> "dev-only-v1";
        };
    }

    private static ObservationRow observationRow(Object[] bound) {
        return new ObservationRow(bytes(bound[1]), bytes(bound[2]), bytes(bound[3]), bytes(bound[4]), (String) bound[5], bytes(bound[6]));
    }

    private static NormalizationRow normalizationRow(Object[] bound) {
        return new NormalizationRow(
                bytes(bound[1]),
                bytes(bound[2]),
                bytes(bound[3]),
                bytes(bound[4]),
                (String) bound[5],
                bytes(bound[6]),
                (String) bound[7],
                bytes(bound[8]),
                bytes(bound[9]));
    }

    private static byte[] bytes(Object value) {
        return value == null ? null : ((byte[]) value).clone();
    }

    private static SQLException duplicateKey() {
        return new SQLException("constraint", "23000", DevOnlyJsonTaskSql.DUPLICATE_KEY);
    }

    private static SQLException chainedDuplicate() {
        SQLException top = new SQLException("wrapper", "HY000", 0);
        top.setNextException(duplicateKey());
        return top;
    }

    private static Object objectCall(Object proxy, String name, Object[] args) {
        return switch (name) {
            case "toString" -> "fake-jdbc";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(name);
        };
    }

    private record ObservationRow(byte[] ref, byte[] snapshot, byte[] contract, byte[] fieldPath, String status, byte[] digest) {

        private boolean sameIdentity(ObservationRow other) {
            return Arrays.equals(ref, other.ref)
                    && Arrays.equals(snapshot, other.snapshot)
                    && Arrays.equals(contract, other.contract)
                    && Arrays.equals(fieldPath, other.fieldPath);
        }
    }

    private record NormalizationRow(
            byte[] ref,
            byte[] snapshot,
            byte[] contract,
            byte[] fieldPath,
            String normalizationStatus,
            byte[] normalizationVersion,
            String conversionStatus,
            byte[] conversionVersion,
            byte[] digest) {

        private boolean sameIdentity(NormalizationRow other) {
            return Arrays.equals(ref, other.ref)
                    && Arrays.equals(snapshot, other.snapshot)
                    && Arrays.equals(contract, other.contract)
                    && Arrays.equals(fieldPath, other.fieldPath)
                    && normalizationStatus.equals(other.normalizationStatus)
                    && Arrays.equals(normalizationVersion, other.normalizationVersion)
                    && conversionStatus.equals(other.conversionStatus)
                    && Arrays.equals(conversionVersion, other.conversionVersion);
        }
    }

    private static final class Script {
        private final List<String> sql = new ArrayList<>();
        private final List<String> calls = new ArrayList<>();
        private final List<ObservationRow> observations = new ArrayList<>();
        private final List<NormalizationRow> normalizations = new ArrayList<>();
        private boolean autoCommit = true;
        private int commits;
        private int rollbacks;
        private boolean closed;
        private boolean chainDuplicate;
        private boolean unrelatedObservationDuplicate;
        private boolean tamperObservationRead;
        private boolean failNormalizationInsert;
        private boolean failDisableAutoCommit;
        private boolean failReadAutoCommit;
        private SQLException commitFailure;
        private SQLException rollbackFailure;
        private SQLException closeFailure;
    }
}
