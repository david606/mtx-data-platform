package com.mtx.rdp.writer.devonly.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DevOnlyJsonTaskStoreTest {

    private static final Instant MOMENT = Instant.parse("2026-12-02T12:00:00Z");

    @Test
    void sqlUsesQualifiedNamesWithoutInsertIgnore() {
        for (String sql : List.of(
                DevOnlyJsonTaskSql.SELECT_TASK_EXISTS,
                DevOnlyJsonTaskSql.INSERT_TASK,
                DevOnlyJsonTaskSql.INSERT_CONTRACT,
                DevOnlyJsonTaskSql.INSERT_MAPPING,
                DevOnlyJsonTaskSql.LOCK_PENDING,
                DevOnlyJsonTaskSql.MARK_RUNNING,
                DevOnlyJsonTaskSql.LOCK_RUNNING,
                DevOnlyJsonTaskSql.COMPLETE_TASK,
                DevOnlyJsonTaskSql.FAIL_TASK)) {
            assertTrue(sql.contains("mtx_rdp_dev_only.dev_only_json_field_"));
            assertFalse(sql.contains("dev_only_exec_"));
            assertFalse(sql.toUpperCase().contains("INSERT IGNORE"));
        }
    }

    @Test
    void submitCommitsTaskAndCopiesTogether() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        assertInstanceOf(DevOnlyJsonSubmitResult.Accepted.class, result);
        assertEquals(1, script.commits);
        assertEquals(List.of(
                DevOnlyJsonTaskSql.SELECT_TASK_EXISTS,
                DevOnlyJsonTaskSql.INSERT_TASK,
                DevOnlyJsonTaskSql.INSERT_CONTRACT,
                DevOnlyJsonTaskSql.INSERT_MAPPING), script.sql);
    }

    @Test
    void contractInsertFailureRollsBackEntireSubmit() {
        Script script = new Script();
        script.failInsertContract = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertTrue(script.sql.contains(DevOnlyJsonTaskSql.INSERT_TASK));
        assertFalse(script.sql.contains(DevOnlyJsonTaskSql.INSERT_MAPPING));
    }

    @Test
    void mappingInsertFailureRollsBackEntireSubmit() {
        Script script = new Script();
        script.failInsertMapping = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void taskInsertFailureRollsBackBeforeCopies() {
        Script script = new Script();
        script.failInsertTask = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));
        assertEquals(1, script.rollbacks);
        assertFalse(script.sql.contains(DevOnlyJsonTaskSql.INSERT_CONTRACT));
    }

    @Test
    void unpublishedSnapshotRejectedWithoutSql() {
        Script script = new Script();
        DevOnlyJsonTaskSnapshotCopy snapshot = new DevOnlyJsonTaskSnapshotCopy(
                "snap-1",
                "rev-1",
                "dev-only-family",
                ExternalContractVersion.declared("v1"),
                List.of(entry()),
                List.of(mapping()),
                DevOnlyJsonSnapshotCopyStatus.REGISTERED);

        DevOnlyJsonSubmitResult result = new DevOnlyJsonTaskStore(connection(script)).submit(draft("task-1"), snapshot, MOMENT);

        assertInstanceOf(DevOnlyJsonSubmitResult.Rejected.class, result);
        assertEquals(0, script.sql.size());
    }

    @Test
    void duplicateTaskIdRejected() {
        Script script = new Script();
        script.taskExists = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.Rejected.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));
        assertEquals(0, script.insertTasks);
    }

    @Test
    void claimPendingTask() {
        Script script = new Script();
        script.pendingTaskId = "task-1";
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonClaimResult result = store.claim("worker-1", MOMENT);

        assertInstanceOf(DevOnlyJsonClaimResult.Claimed.class, result);
        assertEquals(List.of(DevOnlyJsonTaskSql.LOCK_PENDING, DevOnlyJsonTaskSql.MARK_RUNNING), script.sql);
        assertEquals(1, script.commits);
    }

    @Test
    void runningTaskIsNotAutoReclaimed() {
        Script script = new Script();
        script.pendingTaskId = null;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonClaimResult.None.class, store.claim("worker-1", MOMENT));
        assertFalse(script.sql.contains(DevOnlyJsonTaskSql.MARK_RUNNING));
    }

    @Test
    void lockRejectsWorkerMismatch() {
        Script script = runningScript("worker-1");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonLockResult result = store.lockForExecute("task-1", "worker-2");

        assertInstanceOf(DevOnlyJsonLockResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
    }

    @Test
    void completeRequiresExecuteTransaction() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(
                DevOnlyJsonCompleteResult.DefiniteFailure.class,
                store.complete("task-1", "worker-1", completion(ExecTaskStatus.SUCCEEDED)));
    }

    @Test
    void findReturnsTaskFixedCopies() {
        Script script = storedTaskScript();
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonTaskLoaded loaded = store.find("task-1").orElseThrow();

        assertEquals("rev-1", loaded.snapshotCopy().snapshotRevision());
        assertEquals(1, loaded.snapshotCopy().fieldMappings().size());
        assertEquals("ITEM.NAME", loaded.snapshotCopy().fieldMappings().getFirst().proposedType());
        assertTrue(script.sql.contains(DevOnlyJsonTaskSql.SELECT_TASK));
        assertTrue(script.sql.contains(DevOnlyJsonTaskSql.SELECT_CONTRACTS));
        assertTrue(script.sql.contains(DevOnlyJsonTaskSql.SELECT_MAPPINGS));
    }

    @Test
    void failInSeparateTransactionAfterRollbackPath() {
        Script script = new Script();
        script.failUpdateCount = 1;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonFailResult result = store.fail("task-1", "worker-1", "db-down", MOMENT);

        assertInstanceOf(DevOnlyJsonFailResult.Recorded.class, result);
        assertEquals(1, script.commits);
        assertEquals(List.of(DevOnlyJsonTaskSql.FAIL_TASK), script.sql.stream().filter(s -> s.equals(DevOnlyJsonTaskSql.FAIL_TASK)).toList());
    }

    @Test
    void failDoesNotFakeSuccessWhenUpdateMisses() {
        Script script = new Script();
        script.failUpdateCount = 0;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonFailResult.Unchanged.class, store.fail("task-1", "worker-1", "db-down", MOMENT));
        assertEquals(1, script.rollbacks);
    }

    @Test
    void draftToStringOmitsRawPayloadContent() {
        DevOnlyJsonTaskSubmitDraft draft = draft("task-1");
        assertFalse(draft.toString().contains("tea"));
        assertTrue(draft.toString().contains("rawPayloadBytes="));
    }

    @Test
    void draftRejectsNullRawPayload() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new DevOnlyJsonTaskSubmitDraft(
                        true,
                        null,
                        RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff"),
                        "snap-1",
                        "item",
                        "task-1",
                        MOMENT));
    }

    @Test
    void draftRejectsEmptyRawPayload() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new DevOnlyJsonTaskSubmitDraft(
                        true,
                        new byte[0],
                        RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff"),
                        "snap-1",
                        "item",
                        "task-1",
                        MOMENT));
    }

    @Test
    void draftKeepsDefensiveRawPayloadCopy() {
        byte[] source = "{\"item\":\"tea\"}".getBytes();
        DevOnlyJsonTaskSubmitDraft draft = draft("task-1");
        source[0] = 'X';
        assertEquals('{', draft.rawPayload()[0]);
    }

    @Test
    void submitRollbackSuccessRestoresAutoCommit() {
        Script script = new Script();
        script.failInsertTask = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));

        assertEquals(1, script.rollbacks);
        assertTrue(script.calls.stream().anyMatch(call -> call.equals("setAutoCommit:true")));
        assertFalse(script.closed);
    }

    @Test
    void submitRollbackFailureClosesConnectionWithoutAutoCommit() {
        Script script = new Script();
        script.failInsertTask = true;
        script.rollbackFailure = new SQLException("rollback failed");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        assertInstanceOf(DevOnlyJsonSubmitResult.CommitUnknown.class, result);
        assertEquals(1, script.rollbacks);
        assertTrue(script.closed);
        assertEquals(0, script.calls.stream().filter(call -> call.equals("setAutoCommit:true")).count());
        assertFalse(script.sql.contains(DevOnlyJsonTaskSql.INSERT_CONTRACT));
    }

    @Test
    void restoreAutoCommitFailureReleasesConnection() {
        Script script = new Script();
        script.failInsertTask = true;
        script.setAutoCommitFailure = new SQLException("setAutoCommit failed");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
        assertTrue(script.closed);
        assertEquals("close", script.calls.get(script.calls.size() - 1));
    }

    @Test
    void discardConnectionIsIdempotent() {
        Script script = new Script();
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));
        store.discardConnection();
        store.discardConnection();
        assertEquals(1, script.calls.stream().filter("close"::equals).count());
    }

    @Test
    void claimRollbackFailureDoesNotExecuteFurtherSql() {
        Script script = new Script();
        script.pendingTaskId = "task-1";
        script.claimUpdateCount = 0;
        script.rollbackFailure = new SQLException("rollback failed");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonClaimResult.CommitUnknown.class, store.claim("worker-1", MOMENT));
        assertTrue(script.closed);
        assertEquals(0, script.commits);
        assertEquals(0, script.calls.stream().filter(call -> call.equals("setAutoCommit:true")).count());
    }

    @Test
    void commitUnknownDoesNotTriggerImplicitRetry() {
        Script script = new Script();
        script.commitFailure = new SQLException("commit failed");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult first = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);
        assertInstanceOf(DevOnlyJsonSubmitResult.CommitUnknown.class, first);

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, store.submit(draft("task-2"), publishedSnapshot(), MOMENT));
        assertEquals(1, script.calls.stream().filter("commit"::equals).count());
    }

    @Test
    void duplicateKeyOnTaskInsertRejectedWithRollback() {
        Script script = new Script();
        script.duplicateOnTaskInsert = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.Rejected.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void duplicateKeyOnContractInsertIsDefiniteFailure() {
        Script script = new Script();
        script.duplicateOnContractInsert = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
        assertFalse(result instanceof DevOnlyJsonSubmitResult.Rejected);
    }

    @Test
    void duplicateKeyOnMappingInsertIsDefiniteFailure() {
        Script script = new Script();
        script.duplicateOnMappingInsert = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, store.submit(draft("task-1"), publishedSnapshot(), MOMENT));
        assertEquals(1, script.rollbacks);
    }

    @Test
    void duplicateKeyWhenPhaseUnknownIsDefiniteFailure() {
        Script script = new Script();
        script.duplicateOnExistsCheck = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, result);
        assertEquals(1, script.rollbacks);
    }

    @Test
    void beginFailureClosesConnectionWithoutSqlOrCommit() {
        Script script = new Script();
        script.failDisableAutoCommit = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        DevOnlyJsonSubmitResult.DefiniteFailure failure = assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, result);
        assertEquals("未能开始本次提交事务", failure.reason());
        assertFalse(failure.connectionReusable());
        assertEquals(1, script.calls.stream().filter("close"::equals).count());
        assertEquals(0, script.sql.size());
        assertEquals(0, script.commits);
        assertEquals(0, script.calls.stream().filter("setAutoCommit:true"::equals).count());
    }

    @Test
    void readAutoCommitFailureClosesConnection() {
        Script script = new Script();
        script.failReadAutoCommit = true;
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        DevOnlyJsonSubmitResult result = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);

        DevOnlyJsonSubmitResult.DefiniteFailure failure = assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, result);
        assertEquals("连接不可用", failure.reason());
        assertFalse(failure.connectionReusable());
        assertEquals(1, script.calls.stream().filter("close"::equals).count());
        assertEquals(0, script.sql.size());
        assertEquals(0, script.commits);
    }

    @Test
    void closeFailureKeepsConnectionUnusableWithoutRetryingClose() {
        Script script = new Script();
        script.closeFailure = new SQLException("close failed");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));

        store.discardConnection();
        store.discardConnection();

        assertEquals(1, script.calls.stream().filter("close"::equals).count());
        DevOnlyJsonSubmitResult again = store.submit(draft("task-1"), publishedSnapshot(), MOMENT);
        assertInstanceOf(DevOnlyJsonSubmitResult.DefiniteFailure.class, again);
        assertEquals(0, script.sql.size());
        assertEquals(0, script.commits);
    }

    @Test
    void discardExecutionRollbackFailureSkipsAutoCommit() {
        Script script = runningScript("worker-1");
        script.rollbackFailure = new SQLException("rollback failed");
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));
        assertInstanceOf(DevOnlyJsonLockResult.Locked.class, store.lockForExecute("task-1", "worker-1"));

        store.discardExecutionTransaction();

        assertTrue(script.closed);
        assertEquals(0, script.calls.stream().filter(call -> call.equals("setAutoCommit:true")).count());
    }

    private static DevOnlyJsonTaskSubmitDraft draft(String taskId) {
        return new DevOnlyJsonTaskSubmitDraft(
                true,
                "{\"item\":\"tea\"}".getBytes(),
                RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff"),
                "snap-1",
                "item",
                taskId,
                MOMENT);
    }

    private static DevOnlyJsonTaskSnapshotCopy publishedSnapshot() {
        return new DevOnlyJsonTaskSnapshotCopy(
                "snap-1",
                "rev-1",
                "dev-only-family",
                ExternalContractVersion.declared("dev-only-v1"),
                List.of(entry()),
                List.of(mapping()),
                DevOnlyJsonSnapshotCopyStatus.PUBLISHED);
    }

    private static SnapshotContractVersionEntry entry() {
        return new SnapshotContractVersionEntry(
                "snap-1",
                "cv-1",
                com.mtx.rdp.core.contract.ContractFamilyId.of("dev-only-family"),
                ExternalContractVersion.declared("dev-only-v1"));
    }

    private static DevOnlyJsonFieldMappingCopy mapping() {
        return new DevOnlyJsonFieldMappingCopy("item", "ITEM.NAME", "mv-1", true);
    }

    private static DevOnlyJsonTaskCompletion completion(ExecTaskStatus status) {
        return new DevOnlyJsonTaskCompletion(status, MOMENT, java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty());
    }

    private static Script runningScript(String workerId) {
        Script script = storedTaskScript();
        script.taskStatus = "RUNNING";
        script.workerId = workerId;
        return script;
    }

    private static Script storedTaskScript() {
        Script script = new Script();
        script.taskExistsForSelect = true;
        script.taskStatus = "PENDING";
        script.workerId = "worker-1";
        return script;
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
                    if (script.setAutoCommitFailure != null && Boolean.TRUE.equals(args[0])) {
                        throw script.setAutoCommitFailure;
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
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "setString", "setBytes", "setTimestamp", "setInt", "setNull" -> null;
                case "executeUpdate" -> updateCount(script, sql);
                case "executeQuery" -> {
                    if (script.duplicateOnExistsCheck && sql.equals(DevOnlyJsonTaskSql.SELECT_TASK_EXISTS)) {
                        throw duplicateKey();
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

    private static SQLException duplicateKey() {
        return new SQLException("Duplicate entry", "23000", DevOnlyJsonTaskSql.DUPLICATE_KEY);
    }

    private static int updateCount(Script script, String sql) throws SQLException {
        if (sql.equals(DevOnlyJsonTaskSql.INSERT_TASK)) {
            script.insertTasks++;
            if (script.duplicateOnTaskInsert) {
                throw duplicateKey();
            }
            if (script.failInsertTask) {
                throw new SQLException("insert task");
            }
            return 1;
        }
        if (sql.equals(DevOnlyJsonTaskSql.INSERT_CONTRACT)) {
            script.insertContracts++;
            if (script.duplicateOnContractInsert) {
                throw duplicateKey();
            }
            if (script.failInsertContract) {
                throw new SQLException("insert contract");
            }
            return 1;
        }
        if (sql.equals(DevOnlyJsonTaskSql.INSERT_MAPPING)) {
            script.insertMappings++;
            if (script.duplicateOnMappingInsert) {
                throw duplicateKey();
            }
            if (script.failInsertMapping) {
                throw new SQLException("insert mapping");
            }
            return 1;
        }
        if (sql.equals(DevOnlyJsonTaskSql.MARK_RUNNING)) {
            return script.claimUpdateCount;
        }
        if (sql.equals(DevOnlyJsonTaskSql.COMPLETE_TASK)) {
            return script.completeUpdateCount;
        }
        if (sql.equals(DevOnlyJsonTaskSql.FAIL_TASK)) {
            return script.failUpdateCount;
        }
        throw new UnsupportedOperationException(sql);
    }

    private static ResultSet query(Script script, String sql) {
        boolean hit = switch (sql) {
            case String s when s.equals(DevOnlyJsonTaskSql.SELECT_TASK_EXISTS) -> script.taskExists;
            case String s when s.equals(DevOnlyJsonTaskSql.LOCK_PENDING) -> script.pendingTaskId != null;
            case String s when s.startsWith(DevOnlyJsonTaskSql.SELECT_TASK) -> script.taskExistsForSelect;
            case String s when s.equals(DevOnlyJsonTaskSql.SELECT_CONTRACTS) -> true;
            case String s when s.equals(DevOnlyJsonTaskSql.SELECT_MAPPINGS) -> true;
            default -> false;
        };
        int rows = switch (sql) {
            case String s when s.equals(DevOnlyJsonTaskSql.SELECT_CONTRACTS) -> 1;
            case String s when s.equals(DevOnlyJsonTaskSql.SELECT_MAPPINGS) -> 1;
            default -> hit ? 1 : 0;
        };
        int[] remaining = new int[] {rows};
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
                case "getString" -> text(script, sql, (Integer) args[0]);
                case "getInt" -> {
                    int column = (Integer) args[0];
                    if (sql.startsWith("SELECT") && sql.contains("dev_only_json_field_task") && column == 2) {
                        yield 1;
                    }
                    if (sql.equals(DevOnlyJsonTaskSql.SELECT_CONTRACTS) && column == 4) {
                        yield 0;
                    }
                    if (sql.equals(DevOnlyJsonTaskSql.SELECT_MAPPINGS) && column == 4) {
                        yield 1;
                    }
                    yield 0;
                }
                case "getBytes" -> {
                    if (sql.equals(DevOnlyJsonTaskSql.LOCK_PENDING)) {
                        yield null;
                    }
                    yield RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff").toBytes();
                }
                case "getTimestamp" -> Timestamp.from(MOMENT);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static String text(Script script, String sql, int column) {
        if (sql.equals(DevOnlyJsonTaskSql.LOCK_PENDING)) {
            return script.pendingTaskId;
        }
        if (sql.equals(DevOnlyJsonTaskSql.SELECT_MAPPINGS)) {
            return switch (column) {
                case 1 -> "item";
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
            case 5 -> "item";
            case 7 -> script.taskStatus;
            case 8 -> script.workerId;
            case 12 -> "snap-1";
            case 13 -> "rev-1";
            case 14 -> "dev-only-family";
            default -> "dev-only-v1";
        };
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
        private boolean autoCommit = true;
        private int commits;
        private int rollbacks;
        private boolean closed;
        private boolean taskExists;
        private boolean taskExistsForSelect;
        private String pendingTaskId;
        private String taskStatus = "PENDING";
        private String workerId = "worker-1";
        private boolean failInsertTask;
        private boolean failInsertContract;
        private boolean failInsertMapping;
        private int insertTasks;
        private int insertContracts;
        private int insertMappings;
        private int claimUpdateCount = 1;
        private int completeUpdateCount = 1;
        private int failUpdateCount = 1;
        private SQLException commitFailure;
        private SQLException rollbackFailure;
        private SQLException setAutoCommitFailure;
        private SQLException closeFailure;
        private boolean failDisableAutoCommit;
        private boolean failReadAutoCommit;
        private boolean duplicateOnTaskInsert;
        private boolean duplicateOnContractInsert;
        private boolean duplicateOnMappingInsert;
        private boolean duplicateOnExistsCheck;
    }
}