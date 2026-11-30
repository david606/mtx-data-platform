package com.mtx.rdp.writer.payload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class MysqlRawPayloadStoreTest {

    @Test
    void bindsReferenceAndPayloadAsBytes() throws Exception {
        Script script = new Script();
        MysqlRawPayloadStore store = store(script);
        byte[] payload = "{\"n\":1}".getBytes(StandardCharsets.UTF_8);
        payload[0] = 'X';
        byte[] original = payload.clone();

        RawPayloadSaveResult saved = store.save(payload);
        payload[0] = 'Y';

        RawPayloadSaveResult.Accepted accepted = assertInstanceOf(RawPayloadSaveResult.Accepted.class, saved);
        assertEquals(16, script.boundReference.length);
        assertArrayEquals(accepted.reference().toBytes(), script.boundReference);
        assertArrayEquals(original, script.boundPayload);
        assertEquals(1, script.inserts);
        assertEquals(1, script.commits);
        assertEquals(0, script.rollbacks);
        assertTrue(script.sql.get(0).startsWith("INSERT INTO caller_table "));
        assertNoSchemaChange(script);
    }

    @Test
    void readsBytesWithoutCharsetConversion() {
        Script script = new Script();
        byte[] payload = new byte[] {(byte) 0xff, 0x00, (byte) 0xfe, (byte) 0xe4, (byte) 0xb8, (byte) 0xad};
        script.stored = payload.clone();
        MysqlRawPayloadStore store = store(script);
        RawPayloadSaveResult.Accepted accepted =
                assertInstanceOf(RawPayloadSaveResult.Accepted.class, store.save(payload));

        RawPayloadReadResult read = store.read(accepted.reference());
        byte[] found = assertInstanceOf(RawPayloadReadResult.Found.class, read).payload();
        found[0] = 1;

        byte[] reread = assertInstanceOf(RawPayloadReadResult.Found.class, store.read(accepted.reference())).payload();
        assertArrayEquals(payload, reread);
        assertTrue(script.sql.stream().anyMatch(sql -> sql.startsWith("SELECT payload_bytes ")));
        assertNoSchemaChange(script);
    }

    @Test
    void keepsEmptyArrayAndRejectsNullBeforeSql() {
        Script script = new Script();
        MysqlRawPayloadStore store = store(script);

        RawPayloadSaveResult.Accepted accepted =
                assertInstanceOf(RawPayloadSaveResult.Accepted.class, store.save(new byte[0]));
        script.stored = new byte[0];
        RawPayloadReadResult.Found empty = assertInstanceOf(
                RawPayloadReadResult.Found.class, store.read(accepted.reference()));
        assertEquals(0, empty.payload().length);

        Script untouched = new Script();
        untouched.failIfTouched = true;
        RawPayloadSaveResult missing = store(untouched).save(null);
        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, missing);
        assertEquals(0, untouched.inserts);
    }

    @Test
    void sameBodyCreatesTwoReferences() {
        Script script = new Script();
        MysqlRawPayloadStore store = store(script);
        byte[] payload = new byte[] {1, 2, 3};

        RawPayloadRef first = assertInstanceOf(RawPayloadSaveResult.Accepted.class, store.save(payload)).reference();
        RawPayloadRef second = assertInstanceOf(RawPayloadSaveResult.Accepted.class, store.save(payload)).reference();

        assertNotEquals(first, second);
        assertEquals(2, script.inserts);
    }

    @Test
    void missingRowIsNotARolledBackCommit() {
        Script script = new Script();
        MysqlRawPayloadStore store = store(script);
        RawPayloadRef reference = RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

        assertInstanceOf(RawPayloadReadResult.Missing.class, store.read(reference));
        assertEquals(0, script.rollbacks);
        assertEquals(0, script.commits);
    }

    @Test
    void insertFailureWithRollbackIsDefiniteFailure() {
        Script script = new Script();
        script.insertFailure = new SQLException("insert failed");
        MysqlRawPayloadStore store = store(script);

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, store.save(new byte[] {1}));
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertEquals(1, script.inserts);
    }

    @Test
    void rollbackFailureIsCommitUnknown() {
        Script script = new Script();
        script.insertFailure = new SQLException("insert failed");
        script.rollbackFailure = new SQLException("rollback failed");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.CommitUnknown.class, result);
        assertEquals(0, script.commits);
        assertEquals(1, script.inserts);
    }

    @Test
    void commitExceptionIsNotOrdinaryFailureAndDoesNotRetry() {
        Script script = new Script();
        script.commitFailure = new SQLException("commit failed", "HY000", 1153);

        RawPayloadSaveResult result = store(script).save(new byte[] {9});

        RawPayloadSaveResult.CommitUnknown unknown = assertInstanceOf(RawPayloadSaveResult.CommitUnknown.class, result);
        assertEquals(true, unknown.detail().contains("SQLState=HY000"));
        assertEquals(true, unknown.detail().contains("错误码=1153"));
        assertEquals(1, script.inserts);
        assertEquals(1, script.commits);
        assertEquals(0, script.rollbacks);
        assertEquals(false, result.connectionReusable());
        assertEquals(List.of(false), script.setAutoCommitValues);
    }

    @Test
    void rejectsCallerTransactionWithoutTouchingIt() {
        Script script = new Script();
        script.autoCommit = false;

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, result);
        assertEquals(true, result.connectionReusable());
        assertEquals(0, script.inserts);
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
        assertEquals(List.of(), script.setAutoCommitValues);
        assertEquals(false, script.autoCommit);
        assertEquals(List.of("getAutoCommit"), script.calls);
    }

    @Test
    void unreadableAutoCommitIsNotCommitUnknown() {
        Script script = new Script();
        script.getAutoCommitFailure = new SQLException("cannot read");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, result);
        assertEquals(false, result.connectionReusable());
        assertEquals(0, script.inserts);
        assertEquals(List.of("getAutoCommit"), script.calls);
    }

    @Test
    void failedManualCommitSwitchDoesNotInsert() {
        Script script = new Script();
        script.disableAutoCommitFailure = new SQLException("cannot disable");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, result);
        assertEquals(false, result.connectionReusable());
        assertEquals(0, script.inserts);
        assertEquals(0, script.commits);
        assertEquals(0, script.rollbacks);
        assertEquals(List.of("getAutoCommit", "setAutoCommit:false"), script.calls);
    }

    @Test
    void successfulCommitRunsOnceAndRestoresAutoCommit() {
        Script script = new Script();

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.Accepted.class, result);
        assertEquals(true, result.connectionReusable());
        assertEquals(1, script.commits);
        assertEquals(List.of(false, true), script.setAutoCommitValues);
        assertEquals(true, script.autoCommit);
    }

    @Test
    void commitFailureStopsAllFurtherCalls() {
        Script script = new Script();
        script.commitFailure = new SQLException("commit failed");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.CommitUnknown.class, result);
        assertEquals(1, script.commits);
        assertEquals(0, script.rollbacks);
        assertEquals(List.of(false), script.setAutoCommitValues);
        assertEquals("commit", script.calls.get(script.calls.size() - 1));
    }

    @Test
    void rollbackSuccessRestoresConnection() {
        Script script = new Script();
        script.insertFailure = new SQLException("insert failed");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, result);
        assertEquals(true, result.connectionReusable());
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertEquals(List.of(false, true), script.setAutoCommitValues);
        assertEquals(true, script.autoCommit);
    }

    @Test
    void rollbackFailureStopsAllFurtherCalls() {
        Script script = new Script();
        script.insertFailure = new SQLException("insert failed");
        script.rollbackFailure = new SQLException("rollback failed");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.CommitUnknown.class, result);
        assertEquals(false, result.connectionReusable());
        assertEquals(1, script.rollbacks);
        assertEquals(0, script.commits);
        assertEquals(List.of(false), script.setAutoCommitValues);
        assertEquals("rollback", script.calls.get(script.calls.size() - 1));
    }

    @Test
    void restoreFailureKeepsCommitResultAndDiscardsConnection() {
        Script script = new Script();
        script.restoreFailure = new SQLException("restore failed");

        RawPayloadSaveResult result = store(script).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.Accepted.class, result);
        assertEquals(false, result.connectionReusable());
        assertEquals(1, script.commits);
        assertEquals(0, script.rollbacks);
        assertEquals(List.of(false, true), script.setAutoCommitValues);
        assertEquals("setAutoCommit:true", script.calls.get(script.calls.size() - 1));
    }

    @Test
    void rejectsUnqualifiedTableName() {
        assertThrows(IllegalArgumentException.class, () -> new MysqlRawPayloadStore(connection(new Script()), "a.b"));
        assertThrows(IllegalArgumentException.class, () -> new MysqlRawPayloadStore(connection(new Script()), ""));
    }

    private static MysqlRawPayloadStore store(Script script) {
        return new MysqlRawPayloadStore(connection(script), "caller_table");
    }

    private static void assertNoSchemaChange(Script script) {
        for (String sql : script.sql) {
            String normalized = sql.toLowerCase();
            assertTrue(!normalized.contains("create") && !normalized.contains("alter")
                    && !normalized.contains("drop") && !normalized.contains("delete")
                    && !normalized.contains("truncate"));
        }
    }

    private static Connection connection(Script script) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            if (script.failIfTouched) {
                throw new SQLException("null 路径不应访问连接");
            }
            return switch (method.getName()) {
                case "getAutoCommit" -> {
                    script.calls.add("getAutoCommit");
                    script.getAutoCommitCalls++;
                    if (script.getAutoCommitFailure != null) {
                        throw script.getAutoCommitFailure;
                    }
                    yield script.autoCommit;
                }
                case "setAutoCommit" -> {
                    boolean enabled = (Boolean) args[0];
                    script.calls.add("setAutoCommit:" + enabled);
                    script.setAutoCommitValues.add(enabled);
                    if (!enabled && script.disableAutoCommitFailure != null) {
                        throw script.disableAutoCommitFailure;
                    }
                    if (enabled && script.restoreFailure != null) {
                        throw script.restoreFailure;
                    }
                    script.autoCommit = enabled;
                    yield null;
                }
                case "prepareStatement" -> {
                    script.calls.add("prepareStatement");
                    yield statement(script, (String) args[0]);
                }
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
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static PreparedStatement statement(Script script, String sql) {
        script.sql.add(sql);
        boolean insert = sql.startsWith("INSERT");
        if (insert) {
            script.inserts++;
        }
        byte[][] bound = new byte[2][];
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "setBytes" -> {
                    bound[(int) args[0] - 1] = Arrays.copyOf((byte[]) args[1], ((byte[]) args[1]).length);
                    if (insert && (int) args[0] == 1) {
                        script.boundReference = bound[0];
                    }
                    if (insert && (int) args[0] == 2) {
                        script.boundPayload = bound[1];
                    }
                    yield null;
                }
                case "executeUpdate" -> {
                    if (script.insertFailure != null) {
                        throw script.insertFailure;
                    }
                    script.stored = script.boundPayload == null ? null : script.boundPayload.clone();
                    script.storedReference = script.boundReference == null ? null : script.boundReference.clone();
                    yield 1;
                }
                case "executeQuery" -> resultSet(script, bound[0]);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, handler);
    }

    private static ResultSet resultSet(Script script, byte[] requested) {
        boolean hit = script.stored != null && Arrays.equals(script.storedReference, requested);
        boolean[] consumed = new boolean[1];
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> {
                    if (!hit || consumed[0]) {
                        yield false;
                    }
                    consumed[0] = true;
                    yield true;
                }
                case "getBytes" -> script.stored.clone();
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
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
        private final List<Boolean> setAutoCommitValues = new ArrayList<>();
        private boolean autoCommit = true;
        private int getAutoCommitCalls;
        private int inserts;
        private int commits;
        private int rollbacks;
        private SQLException getAutoCommitFailure;
        private SQLException disableAutoCommitFailure;
        private SQLException restoreFailure;
        private byte[] boundReference;
        private byte[] boundPayload;
        private byte[] stored;
        private byte[] storedReference;
        private SQLException insertFailure;
        private SQLException commitFailure;
        private SQLException rollbackFailure;
        private boolean failIfTouched;
    }
}
