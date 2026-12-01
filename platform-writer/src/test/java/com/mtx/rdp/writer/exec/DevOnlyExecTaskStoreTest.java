package com.mtx.rdp.writer.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCompletion;
import com.mtx.rdp.core.exec.ExecCreateResult;
import com.mtx.rdp.core.exec.ExecTaskDraft;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DevOnlyExecTaskStoreTest {

    private static final Instant MOMENT = Instant.parse("2026-11-30T12:00:00Z");

    @Test
    void statementsUseQualifiedNamesAndDoNotRewriteConflicts() {
        for (String sql : List.of(
                DevOnlyExecSql.SELECT_BY_REQUEST_KEY,
                DevOnlyExecSql.INSERT_TASK,
                DevOnlyExecSql.LOCK_PENDING,
                DevOnlyExecSql.LOCK_PENDING_BY_REQUEST_KEY,
                DevOnlyExecSql.SELECT_TASK_STATE,
                DevOnlyExecSql.SELECT_ATTEMPT_STATE,
                DevOnlyExecSql.SELECT_RUNNING,
                DevOnlyExecSql.SELECT_PAYLOAD_REF,
                DevOnlyExecSql.MARK_RUNNING,
                DevOnlyExecSql.INSERT_ATTEMPT,
                DevOnlyExecSql.COMPLETE_TASK,
                DevOnlyExecSql.COMPLETE_ATTEMPT)) {
            assertTrue(sql.contains("mtx_rdp_dev_only.dev_only_exec_"));
            assertFalse(sql.contains("DELETE"));
            assertFalse(sql.contains("USE "));
            assertFalse(sql.contains("ON DUPLICATE KEY UPDATE"));
        }
        assertFalse(DevOnlyExecSql.SELECT_RUNNING.contains("FOR UPDATE"));
        assertFalse(DevOnlyExecSql.SELECT_RUNNING.contains("UPDATE "));
        assertTrue(DevOnlyExecSql.SELECT_RUNNING.contains("status = 'RUNNING'"));
    }

    @Test
    void alreadyOpenTransactionIsLeftUntouched() {
        Script script = new Script();
        script.autoCommit = false;
        DevOnlyExecTaskStore store = new DevOnlyExecTaskStore(connection(script));

        ExecCreateResult created = store.create(
                new ExecTaskDraft("Key-A", "sync", RawPayloadRef.generate()), MOMENT);
        ExecClaimResult claimed = store.claim(worker(), MOMENT);
        ExecCompleteResult completed = store.complete(completion());

        assertInstanceOf(ExecCreateResult.DefiniteFailure.class, created);
        assertInstanceOf(ExecClaimResult.DefiniteFailure.class, claimed);
        assertInstanceOf(ExecCompleteResult.DefiniteFailure.class, completed);
        assertTrue(created.connectionReusable());
        assertTrue(claimed.connectionReusable());
        assertTrue(completed.connectionReusable());
        assertEquals(0, script.sql.size());
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
        assertFalse(script.closed);
    }

    @Test
    void twoTasksShareOnePayloadReferenceWithoutCopyingDigest() {
        Script script = new Script();
        RawPayloadRef reference = RawPayloadRef.generate();
        DevOnlyExecTaskStore store = new DevOnlyExecTaskStore(connection(script));

        assertInstanceOf(ExecCreateResult.Created.class,
                store.create(new ExecTaskDraft("Key-A", "sync", reference), MOMENT));
        assertInstanceOf(ExecCreateResult.Created.class,
                store.create(new ExecTaskDraft("Key-B", "sync", reference), MOMENT));

        assertEquals(2, script.inserts);
        assertEquals(2, script.sql.stream().filter(sql -> sql.equals(DevOnlyExecSql.INSERT_TASK)).count());
        assertTrue(script.sql.stream().noneMatch(sql -> sql.contains("payload_length") || sql.contains("payload_sha256")));
        assertFalse(script.boundByteLengths.isEmpty());
        assertTrue(script.boundByteLengths.stream().allMatch(length -> length == 16));
    }

    @Test
    void createReturnsExistingWhenParametersMatch() {
        Script script = new Script();
        RawPayloadRef reference = RawPayloadRef.generate();
        script.storedTaskId = RawPayloadRef.generate().toBytes();
        script.storedType = "sync";
        script.storedRef = reference.toBytes();
        ExecTaskDraft draft = new ExecTaskDraft("Key-A ", "sync", reference);

        ExecCreateResult result = new DevOnlyExecTaskStore(connection(script)).create(draft, MOMENT);

        ExecCreateResult.Existing existing = assertInstanceOf(ExecCreateResult.Existing.class, result);
        assertEquals("Key-A ", existing.task().requestKey());
        assertEquals(0, script.inserts);
        assertEquals(List.of(DevOnlyExecSql.SELECT_BY_REQUEST_KEY), script.sql);
        assertEquals("Key-A ", script.boundStrings.get(0));
    }

    @Test
    void createConflictsWhenStoredParametersDiffer() {
        Script script = new Script();
        script.storedTaskId = RawPayloadRef.generate().toBytes();
        script.storedType = "sync";
        script.storedRef = RawPayloadRef.generate().toBytes();

        ExecCreateResult result = new DevOnlyExecTaskStore(connection(script)).create(
                new ExecTaskDraft("Key-A", "other", RawPayloadRef.fromBytes(script.storedRef)), MOMENT);

        assertInstanceOf(ExecCreateResult.Conflict.class, result);
        assertEquals(0, script.inserts);
    }

    @Test
    void duplicateKeyReadsCommittedRowAndDoesNotTreatItAsBlindSuccess() {
        Script script = new Script();
        script.duplicateInsert = true;
        script.storedTaskId = RawPayloadRef.generate().toBytes();
        script.storedType = "sync";
        script.storedRef = RawPayloadRef.generate().toBytes();
        ExecTaskDraft draft = new ExecTaskDraft("Key-A", "sync", RawPayloadRef.generate());

        ExecCreateResult result = new DevOnlyExecTaskStore(connection(script)).create(draft, MOMENT);

        assertInstanceOf(ExecCreateResult.Conflict.class, result);
        assertEquals(2, script.sql.stream().filter(sql -> sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)).count());
        assertEquals(1, script.inserts);
        assertEquals(1, script.commits);
    }

    @Test
    void integrityStateWithoutDuplicateCodeDoesNotReread() {
        Script script = new Script();
        script.insertFailure = new SQLException("foreign key", "23000", 1452);

        ExecCreateResult result = new DevOnlyExecTaskStore(connection(script)).create(
                new ExecTaskDraft("Key-A", "sync", RawPayloadRef.generate()), MOMENT);

        assertInstanceOf(ExecCreateResult.DefiniteFailure.class, result);
        assertEquals(1, script.sql.stream().filter(sql -> sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)).count());
        assertEquals(1, script.inserts);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void duplicateKeyWithoutCommittedRowIsNotSuccess() {
        Script script = new Script();
        script.duplicateInsert = true;

        ExecCreateResult result = new DevOnlyExecTaskStore(connection(script)).create(
                new ExecTaskDraft("Key-A", "sync", RawPayloadRef.generate()), MOMENT);

        assertInstanceOf(ExecCreateResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void claimByRequestKeyDoesNotLockAnotherPendingTask() {
        Script script = pendingScript();

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT, "Key-A");

        assertInstanceOf(ExecClaimResult.Claimed.class, result);
        assertEquals(List.of(
                DevOnlyExecSql.LOCK_PENDING_BY_REQUEST_KEY,
                DevOnlyExecSql.SELECT_PAYLOAD_REF,
                DevOnlyExecSql.MARK_RUNNING,
                DevOnlyExecSql.INSERT_ATTEMPT), script.sql);
        assertEquals("Key-A", script.boundStrings.get(0));
        assertTrue(script.sql.stream().noneMatch(sql -> sql.equals(DevOnlyExecSql.LOCK_PENDING)));
    }

    @Test
    void readSnapshotDoesNotWrite() {
        Script script = new Script();
        script.storedTaskId = RawPayloadRef.generate().toBytes();
        script.status = "SUCCEEDED";
        script.workerText = worker();
        script.attemptOutcome = "SUCCEEDED";
        script.pipelineOutcome = "SUCCEEDED";
        script.payloadLength = 4;
        script.payloadSha = new byte[32];

        DevOnlyExecRead read = new DevOnlyExecTaskStore(connection(script)).readSnapshot("Key-A");

        DevOnlyExecRead.Ready ready = assertInstanceOf(DevOnlyExecRead.Ready.class, read);
        assertEquals("SUCCEEDED", ready.snapshot().status());
        assertEquals(4, ready.snapshot().payloadLength());
        assertEquals(32, ready.snapshot().payloadSha256().length);
        assertEquals(List.of(DevOnlyExecSql.SELECT_TASK_STATE, DevOnlyExecSql.SELECT_ATTEMPT_STATE), script.sql);
        assertEquals(0, script.inserts);
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
    }

    @Test
    void missingSnapshotDoesNotInsert() {
        Script script = new Script();

        DevOnlyExecRead read = new DevOnlyExecTaskStore(connection(script)).readSnapshot("Key-A");

        assertInstanceOf(DevOnlyExecRead.Missing.class, read);
        assertEquals(List.of(DevOnlyExecSql.SELECT_TASK_STATE), script.sql);
        assertEquals(0, script.inserts);
    }

    @Test
    void readLeavesOpenTransactionUntouched() {
        Script script = new Script();
        script.autoCommit = false;

        DevOnlyExecRead read = new DevOnlyExecTaskStore(connection(script)).readSnapshot("Key-A");

        assertInstanceOf(DevOnlyExecRead.Unavailable.class, read);
        assertEquals(0, script.sql.size());
    }

    @Test
    void claimUsesLockUpdateAndAttemptInOneTransaction() {
        Script script = pendingScript();

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.Claimed.class, result);
        assertEquals(List.of(
                DevOnlyExecSql.LOCK_PENDING,
                DevOnlyExecSql.SELECT_PAYLOAD_REF,
                DevOnlyExecSql.MARK_RUNNING,
                DevOnlyExecSql.INSERT_ATTEMPT), script.sql);
        assertEquals(1, script.commits);
        assertEquals(0, script.rollbacks);
    }

    @Test
    void claimUpdateCountRollsBackBeforeAttemptInsert() {
        Script script = pendingScript();
        script.claimUpdateCount = 0;

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertTrue(script.sql.stream().noneMatch(sql -> sql.equals(DevOnlyExecSql.INSERT_ATTEMPT)));
    }

    @Test
    void attemptInsertFailureRollsBack() {
        Script script = pendingScript();
        script.attemptInsertFailure = new SQLException("insert attempt failed");

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void claimCommitFailureClosesConnectionAndStops() {
        Script script = pendingScript();
        script.commitFailure = new SQLException("commit failed");

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.CommitUnknown.class, result);
        assertEquals(0, script.rollbacks);
        assertTrue(script.closed);
        assertEquals("close", script.calls.get(script.calls.size() - 1));
        assertEquals(4, script.sql.size());
    }

    @Test
    void completeTaskCountRollsBackBeforeAttemptUpdate() {
        Script script = new Script();
        script.taskCompleteCount = 0;

        ExecCompleteResult result = new DevOnlyExecTaskStore(connection(script)).complete(completion());

        assertInstanceOf(ExecCompleteResult.DefiniteFailure.class, result);
        assertEquals(List.of(DevOnlyExecSql.COMPLETE_TASK), script.sql);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void completeRollsBackWhenAttemptCountIsNotOne() {
        Script script = new Script();

        ExecCompleteResult result = new DevOnlyExecTaskStore(connection(script)).complete(completion());
        script.attemptCompleteCount = 0;
        ExecCompleteResult rejected = new DevOnlyExecTaskStore(connection(script)).complete(completion());

        assertInstanceOf(ExecCompleteResult.Completed.class, result);
        assertInstanceOf(ExecCompleteResult.DefiniteFailure.class, rejected);
        assertEquals(1, script.rollbacks);
        assertEquals(1, script.commits);
        assertEquals(2, script.sql.stream().filter(sql -> sql.equals(DevOnlyExecSql.COMPLETE_ATTEMPT)).count());
    }

    @Test
    void queryTimeoutBeforeCommitRollsBackAsDefiniteFailure() {
        Script script = pendingScript();
        script.queryFailure = new SQLTimeoutException("statement timed out");

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.DefiniteFailure.class, result);
        assertEquals(List.of(DevOnlyExecSql.LOCK_PENDING), script.sql);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertFalse(script.closed);
        assertEquals(0, script.calls.stream().filter("commit"::equals).count());
    }

    @Test
    void queryTimeoutBeforeCommitBecomesUnknownWhenRollbackFails() {
        Script script = pendingScript();
        script.queryFailure = new SQLTimeoutException("statement timed out");
        script.rollbackFailure = new SQLException("rollback failed");

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.CommitUnknown.class, result);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertTrue(script.closed);
        assertEquals("close", script.calls.get(script.calls.size() - 1));
    }

    @Test
    void commitTimeoutIsUnknownAndDoesNotCommitAgain() {
        Script script = pendingScript();
        script.commitFailure = new SQLTimeoutException("commit timed out");

        ExecClaimResult result = new DevOnlyExecTaskStore(connection(script)).claim(worker(), MOMENT);

        assertInstanceOf(ExecClaimResult.CommitUnknown.class, result);
        assertEquals(4, script.sql.size());
        assertEquals(1, script.calls.stream().filter("commit"::equals).count());
        assertEquals(0, script.rollbacks);
        assertTrue(script.closed);
    }

    @Test
    void completeUpdateTimeoutRollsBackBeforeCommit() {
        Script script = new Script();
        script.updateFailure = new SQLTimeoutException("statement timed out");

        ExecCompleteResult result = new DevOnlyExecTaskStore(connection(script)).complete(completion());

        assertInstanceOf(ExecCompleteResult.DefiniteFailure.class, result);
        assertEquals(List.of(DevOnlyExecSql.COMPLETE_TASK), script.sql);
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertFalse(script.closed);
    }

    @Test
    void completeCommitTimeoutIsUnknownAndDoesNotUpdateAgain() {
        Script script = new Script();
        script.commitFailure = new SQLTimeoutException("commit timed out");

        ExecCompleteResult result = new DevOnlyExecTaskStore(connection(script)).complete(completion());

        assertInstanceOf(ExecCompleteResult.CommitUnknown.class, result);
        assertEquals(List.of(DevOnlyExecSql.COMPLETE_TASK, DevOnlyExecSql.COMPLETE_ATTEMPT), script.sql);
        assertEquals(1, script.calls.stream().filter("commit"::equals).count());
        assertEquals(0, script.rollbacks);
        assertTrue(script.closed);
    }

    @Test
    void readRunningReportsTaskAndUnfinishedAttemptWithoutWriting() {
        Script script = runningScript();

        DevOnlyRunningRead read = new DevOnlyExecTaskStore(connection(script)).readRunning();

        DevOnlyRunningRead.Found found = assertInstanceOf(DevOnlyRunningRead.Found.class, read);
        assertEquals(1, found.tasks().size());
        DevOnlyRunningRead.Task task = found.tasks().get(0);
        assertEquals(RawPayloadRef.fromBytes(script.runningTaskId), task.taskId());
        assertEquals("old-worker", task.workerId());
        assertEquals(MOMENT, task.startedAt());
        assertEquals(RawPayloadRef.fromBytes(script.runningAttemptId), task.attemptId());
        assertEquals("old-worker", task.attemptWorkerId());
        assertEquals(MOMENT, task.attemptStartedAt());
        assertEquals(List.of(DevOnlyExecSql.SELECT_RUNNING), script.sql);
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
        assertFalse(script.closed);
        assertTrue(script.sql.stream().noneMatch(sql -> sql.contains("UPDATE") || sql.contains("INSERT") || sql.contains("DELETE")));
    }

    @Test
    void readRunningEmptyIsNotAFailure() {
        Script script = new Script();

        DevOnlyRunningRead read = new DevOnlyExecTaskStore(connection(script)).readRunning();

        DevOnlyRunningRead.Found found = assertInstanceOf(DevOnlyRunningRead.Found.class, read);
        assertTrue(found.tasks().isEmpty());
        assertEquals(List.of(DevOnlyExecSql.SELECT_RUNNING), script.sql);
        assertEquals(0, script.commits);
    }

    @Test
    void readRunningFailureDoesNotClaimOrUpdate() {
        Script script = runningScript();
        script.queryFailure = new SQLTimeoutException("statement timed out");

        DevOnlyRunningRead read = new DevOnlyExecTaskStore(connection(script)).readRunning();

        assertInstanceOf(DevOnlyRunningRead.Unavailable.class, read);
        assertFalse(read.connectionReusable());
        assertEquals(List.of(DevOnlyExecSql.SELECT_RUNNING), script.sql);
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
        assertFalse(script.closed);
    }

    @Test
    void duplicateUnfinishedAttemptFailsTheScanWithoutWriting() {
        Script script = runningScript();
        script.runningRows = 2;

        DevOnlyRunningRead read = new DevOnlyExecTaskStore(connection(script)).readRunning();

        DevOnlyRunningRead.Unavailable unavailable = assertInstanceOf(DevOnlyRunningRead.Unavailable.class, read);
        assertEquals("同一任务读到多次未完成尝试", unavailable.detail());
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
        assertTrue(script.sql.stream().noneMatch(sql -> sql.contains("UPDATE")));
    }

    @Test
    void runningTaskIsNotClaimedByANewWorker() {
        Script script = runningScript();
        DevOnlyExecTaskStore store = new DevOnlyExecTaskStore(connection(script));

        DevOnlyRunningRead read = store.readRunning();
        ExecClaimResult claimed = store.claim(worker(), MOMENT);

        assertInstanceOf(DevOnlyRunningRead.Found.class, read);
        assertInstanceOf(ExecClaimResult.None.class, claimed);
        assertTrue(script.sql.contains(DevOnlyExecSql.SELECT_RUNNING));
        assertTrue(script.sql.contains(DevOnlyExecSql.LOCK_PENDING));
        assertTrue(script.sql.stream().noneMatch(sql -> sql.equals(DevOnlyExecSql.MARK_RUNNING)));
        assertTrue(script.sql.stream().noneMatch(sql -> sql.equals(DevOnlyExecSql.INSERT_ATTEMPT)));
    }

    @Test
    void completeCommitFailureDoesNotIssueAnotherUpdate() {
        Script script = new Script();
        script.commitFailure = new SQLException("commit failed");

        ExecCompleteResult result = new DevOnlyExecTaskStore(connection(script)).complete(completion());

        assertInstanceOf(ExecCompleteResult.CommitUnknown.class, result);
        assertEquals(List.of(DevOnlyExecSql.COMPLETE_TASK, DevOnlyExecSql.COMPLETE_ATTEMPT), script.sql);
        assertEquals(0, script.rollbacks);
        assertTrue(script.closed);
    }

    private static Script runningScript() {
        Script script = new Script();
        script.runningRows = 1;
        script.runningTaskId = RawPayloadRef.generate().toBytes();
        script.runningAttemptId = RawPayloadRef.generate().toBytes();
        return script;
    }

    private static Script pendingScript() {
        Script script = new Script();
        script.pendingTaskId = RawPayloadRef.generate().toBytes();
        script.pendingRef = RawPayloadRef.generate().toBytes();
        return script;
    }

    private static ExecCompletion completion() {
        return new ExecCompletion(
                RawPayloadRef.generate(),
                worker(),
                ExecTaskStatus.FAILED,
                "PAYLOAD_READ",
                "按引用读取失败",
                null,
                null,
                null,
                MOMENT);
    }

    private static String worker() {
        return "00112233-4455-4677-8899-aabbccddeeff";
    }

    private static Connection connection(Script script) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "getAutoCommit" -> script.autoCommit;
                case "setAutoCommit" -> {
                    script.autoCommit = (Boolean) args[0];
                    yield null;
                }
                case "prepareStatement" -> statement(script, (String) args[0]);
                case "commit" -> {
                    script.calls.add("commit");
                    script.commits++;
                    if (script.commitFailure != null) {
                        throw script.commitFailure;
                    }
                    yield null;
                }
                case "rollback" -> {
                    script.calls.add("rollback");
                    script.rollbacks++;
                    if (script.rollbackFailure != null) {
                        throw script.rollbackFailure;
                    }
                    yield null;
                }
                case "close" -> {
                    script.calls.add("close");
                    script.closed = true;
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static PreparedStatement statement(Script script, String sql) {
        script.sql.add(sql);
        if (sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)) {
            script.requestReads++;
        }
        List<Object> bound = new ArrayList<>();
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "setString", "setBytes", "setTimestamp", "setInt", "setNull" -> {
                    bound.add(args[1]);
                    script.boundStrings.add(String.valueOf(args[1]));
                    if (args[1] instanceof byte[] bytes) {
                        script.boundByteLengths.add(bytes.length);
                    }
                    if (args[1] instanceof String text && sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)) {
                        script.requestKey = text;
                    }
                    if (args[1] instanceof Timestamp timestamp) {
                        script.boundTimestamp = timestamp;
                    }
                    yield null;
                }
                case "executeUpdate" -> updateCount(script, sql);
                case "executeQuery" -> {
                    if (script.queryFailure != null) {
                        throw script.queryFailure;
                    }
                    yield query(script, sql);
                }
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, handler);
    }

    private static int updateCount(Script script, String sql) throws SQLException {
        if (script.updateFailure != null) {
            throw script.updateFailure;
        }
        if (sql.equals(DevOnlyExecSql.INSERT_TASK)) {
            script.inserts++;
            if (script.insertFailure != null) {
                throw script.insertFailure;
            }
            if (script.duplicateInsert) {
                throw new SQLException("duplicate", "23000", DevOnlyExecSql.DUPLICATE_KEY);
            }
            return 1;
        }
        if (sql.equals(DevOnlyExecSql.INSERT_ATTEMPT)) {
            if (script.attemptInsertFailure != null) {
                throw script.attemptInsertFailure;
            }
            return 1;
        }
        if (sql.equals(DevOnlyExecSql.MARK_RUNNING)) {
            return script.claimUpdateCount;
        }
        if (sql.equals(DevOnlyExecSql.COMPLETE_TASK)) {
            return script.taskCompleteCount;
        }
        if (sql.equals(DevOnlyExecSql.COMPLETE_ATTEMPT)) {
            return script.attemptCompleteCount;
        }
        throw new UnsupportedOperationException(sql);
    }

    private static ResultSet query(Script script, String sql) {
        boolean requestHit = !sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)
                || (script.duplicateInsert
                        ? script.requestReads > 1 && script.storedTaskId != null
                        : script.storedTaskId != null);
        boolean hit = sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY) && requestHit
                || sql.equals(DevOnlyExecSql.LOCK_PENDING) && script.pendingTaskId != null
                || sql.equals(DevOnlyExecSql.LOCK_PENDING_BY_REQUEST_KEY) && script.pendingTaskId != null
                || sql.equals(DevOnlyExecSql.SELECT_PAYLOAD_REF) && script.pendingRef != null
                || sql.equals(DevOnlyExecSql.SELECT_TASK_STATE) && script.storedTaskId != null
                || sql.equals(DevOnlyExecSql.SELECT_ATTEMPT_STATE) && script.attemptOutcome != null;
        int[] remaining = new int[] {sql.equals(DevOnlyExecSql.SELECT_RUNNING) ? script.runningRows : (hit ? 1 : 0)};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> {
                    if (remaining[0] <= 0) {
                        yield false;
                    }
                    remaining[0]--;
                    yield true;
                }
                case "getTimestamp" -> Timestamp.from(MOMENT);
                case "getBytes" -> {
                    int column = (Integer) args[0];
                    if (sql.equals(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)) {
                        yield column == 1 ? script.storedTaskId : script.storedRef;
                    }
                    if (sql.equals(DevOnlyExecSql.LOCK_PENDING)
                            || sql.equals(DevOnlyExecSql.LOCK_PENDING_BY_REQUEST_KEY)) {
                        yield script.pendingTaskId;
                    }
                    if (sql.equals(DevOnlyExecSql.SELECT_TASK_STATE)) {
                        yield script.storedTaskId;
                    }
                    if (sql.equals(DevOnlyExecSql.SELECT_ATTEMPT_STATE)) {
                        yield script.payloadSha;
                    }
                    if (sql.equals(DevOnlyExecSql.SELECT_RUNNING)) {
                        yield column == 1 ? script.runningTaskId : script.runningAttemptId;
                    }
                    yield script.pendingRef;
                }
                case "getString" -> text(script, sql, (Integer) args[0]);
                case "getInt" -> {
                    script.lastNull = script.payloadLength == null;
                    yield script.payloadLength == null ? 0 : script.payloadLength;
                }
                case "wasNull" -> script.lastNull;
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static String text(Script script, String sql, int column) {
        if (sql.equals(DevOnlyExecSql.SELECT_TASK_STATE)) {
            return switch (column) {
                case 2 -> script.status;
                case 3 -> script.workerText;
                case 4 -> script.failureCategory;
                case 5 -> script.failureDetail;
                default -> throw new UnsupportedOperationException("column " + column);
            };
        }
        if (sql.equals(DevOnlyExecSql.SELECT_ATTEMPT_STATE)) {
            return switch (column) {
                case 1 -> script.attemptOutcome;
                case 2 -> script.attemptCategory;
                case 3 -> script.pipelineOutcome;
                default -> throw new UnsupportedOperationException("column " + column);
            };
        }
        if (sql.equals(DevOnlyExecSql.SELECT_RUNNING)) {
            return switch (column) {
                case 2, 5 -> "old-worker";
                default -> throw new UnsupportedOperationException("column " + column);
            };
        }
        return script.storedType;
    }

    private static Object objectCall(Object proxy, String name, Object[] args) {
        return switch (name) {
            case "toString" -> "fake-jdbc";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(name);
        };
    }

    private static final class Script {
        private final List<String> sql = new ArrayList<>();
        private final List<String> calls = new ArrayList<>();
        private final List<String> boundStrings = new ArrayList<>();
        private final List<Integer> boundByteLengths = new ArrayList<>();
        private int requestReads;
        private boolean autoCommit = true;
        private int inserts;
        private int commits;
        private int rollbacks;
        private boolean closed;
        private boolean duplicateInsert;
        private SQLException insertFailure;
        private int claimUpdateCount = 1;
        private int taskCompleteCount = 1;
        private int attemptCompleteCount = 1;
        private SQLException attemptInsertFailure;
        private SQLException commitFailure;
        private SQLException queryFailure;
        private SQLException rollbackFailure;
        private SQLException updateFailure;
        private int runningRows;
        private byte[] runningTaskId;
        private byte[] runningAttemptId;
        private byte[] storedTaskId;
        private String storedType;
        private byte[] storedRef;
        private byte[] pendingTaskId;
        private byte[] pendingRef;
        private String requestKey;
        private Timestamp boundTimestamp;
        private boolean lastNull;
        private String status;
        private String workerText;
        private String failureCategory;
        private String failureDetail;
        private String attemptOutcome;
        private String attemptCategory;
        private String pipelineOutcome;
        private Integer payloadLength;
        private byte[] payloadSha;
    }
}
