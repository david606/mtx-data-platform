package com.mtx.rdp.writer.payload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
        assertEquals(original.length, script.boundLength);
        assertArrayEquals(sha256(original), script.boundSha256);
        assertEquals(32, script.boundSha256.length);
        assertEquals(1, script.inserts);
        assertEquals(0, script.updates);
        assertTrue(script.sql.get(0).contains("payload_bytes"));
        assertTrue(script.sql.get(0).contains("payload_length"));
        assertTrue(script.sql.get(0).contains("payload_sha256"));
        assertFalse(script.sql.get(0).contains("UPDATE"));
        assertFalse(script.sql.get(0).contains("ON DUPLICATE"));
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
    void emptyPayloadInsertsZeroLengthAndStandardDigest() {
        Script script = new Script();
        MysqlRawPayloadStore store = store(script);

        assertInstanceOf(RawPayloadSaveResult.Accepted.class, store.save(new byte[0]));

        assertEquals(0L, script.boundLength);
        assertArrayEquals(sha256(new byte[0]), script.boundSha256);
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(script.boundSha256));
        assertEquals(1, script.inserts);
        assertEquals(0, script.updates);
    }

    @Test
    void digestFailureDoesNotTouchTheDatabase() {
        Script script = new Script();
        MysqlRawPayloadStore store = new MysqlRawPayloadStore(connection(script), "caller_table", body -> {
            throw new IllegalStateException("SHA-256 不可用");
        });

        RawPayloadSaveResult failed = store.save(new byte[] {1, 2});
        RawPayloadSaveResult shortDigest = new MysqlRawPayloadStore(
                connection(script), "caller_table", body -> new byte[31]).save(new byte[] {1});

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, failed);
        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, shortDigest);
        assertEquals(0, script.inserts);
        assertEquals(0, script.sql.size());
        assertEquals(List.of(), script.calls);
    }

    @Test
    void duplicateKeyDoesNotOverwriteStoredPayload() {
        Script script = new Script();
        script.stored = new byte[] {7};
        script.storedLength = 1L;
        script.storedSha256 = sha256(script.stored);
        script.insertFailure = new SQLException("duplicate", "23000", 1062);

        RawPayloadSaveResult result = store(script).save(new byte[] {1, 2, 3});

        assertInstanceOf(RawPayloadSaveResult.DefiniteFailure.class, result);
        assertArrayEquals(new byte[] {7}, script.stored);
        assertEquals(1L, script.storedLength);
        assertEquals(0, script.updates);
        assertTrue(script.sql.stream().noneMatch(sql -> sql.startsWith("UPDATE")));
    }

    @Test
    void integrityReadUsesOneSelectForBodyLengthAndDigest() {
        Script script = new Script();
        byte[] payload = new byte[] {4, 5, 6};
        MysqlRawPayloadStore store = store(script);
        RawPayloadRef reference = assertInstanceOf(RawPayloadSaveResult.Accepted.class, store.save(payload)).reference();
        script.sql.clear();

        DevOnlyRawPayloadIntegrity.Present present = assertInstanceOf(
                DevOnlyRawPayloadIntegrity.Present.class, store.readIntegrity(reference));
        present.payload()[0] = 0;

        DevOnlyRawPayloadIntegrity.Present reread = assertInstanceOf(
                DevOnlyRawPayloadIntegrity.Present.class, store.readIntegrity(reference));
        assertArrayEquals(payload, reread.payload());
        assertEquals(payload.length, reread.payloadLength());
        assertArrayEquals(sha256(payload), reread.payloadSha256());
        assertEquals(List.of(
                "SELECT payload_bytes, payload_length, payload_sha256 FROM caller_table WHERE raw_payload_ref = ?",
                "SELECT payload_bytes, payload_length, payload_sha256 FROM caller_table WHERE raw_payload_ref = ?"),
                script.sql);
        assertEquals(0, script.updates);
    }

    @Test
    void integrityReadDistinguishesMissingNullAndOutOfRangeLength() {
        Script missing = new Script();
        assertInstanceOf(DevOnlyRawPayloadIntegrity.Absent.class,
                store(missing).readIntegrity(RawPayloadRef.generate()));

        Script nullLength = storedRow(new byte[] {1}, null, sha256(new byte[] {1}));
        DevOnlyRawPayloadIntegrity.Present noLength = assertInstanceOf(
                DevOnlyRawPayloadIntegrity.Present.class, store(nullLength).readIntegrity(nullLength.reference));
        assertNull(noLength.payloadLength());
        assertArrayEquals(sha256(new byte[] {1}), noLength.payloadSha256());

        Script nullSha = storedRow(new byte[] {1}, 1L, null);
        DevOnlyRawPayloadIntegrity.Present noSha = assertInstanceOf(
                DevOnlyRawPayloadIntegrity.Present.class, store(nullSha).readIntegrity(nullSha.reference));
        assertEquals(1L, noSha.payloadLength());
        assertNull(noSha.payloadSha256());

        Script huge = storedRow(new byte[] {1}, 4294967295L, sha256(new byte[] {1}));
        DevOnlyRawPayloadIntegrity.Present outOfRange = assertInstanceOf(
                DevOnlyRawPayloadIntegrity.Present.class, store(huge).readIntegrity(huge.reference));
        assertEquals(4294967295L, outOfRange.payloadLength());

        Script empty = storedRow(new byte[0], 0L, sha256(new byte[0]));
        DevOnlyRawPayloadIntegrity.Present emptyRow = assertInstanceOf(
                DevOnlyRawPayloadIntegrity.Present.class, store(empty).readIntegrity(empty.reference));
        assertEquals(0, emptyRow.payload().length);
        assertEquals(0L, emptyRow.payloadLength());
        assertArrayEquals(sha256(new byte[0]), emptyRow.payloadSha256());
    }

    @Test
    void unreadableBodyIsNotAnAbsentRow() {
        Script script = storedRow(new byte[] {1}, 1L, sha256(new byte[] {1}));
        script.payloadNull = true;

        assertInstanceOf(DevOnlyRawPayloadIntegrity.Unreadable.class,
                store(script).readIntegrity(script.reference));
        assertEquals(1, script.sql.size());
    }

    @Test
    void rejectsUnqualifiedTableName() {
        assertThrows(IllegalArgumentException.class, () -> new MysqlRawPayloadStore(connection(new Script()), "a.b"));
        assertThrows(IllegalArgumentException.class, () -> new MysqlRawPayloadStore(connection(new Script()), ""));
    }

    private static MysqlRawPayloadStore store(Script script) {
        return new MysqlRawPayloadStore(connection(script), "caller_table");
    }

    private static Script storedRow(byte[] payload, Long length, byte[] sha256) {
        Script script = new Script();
        script.reference = RawPayloadRef.generate();
        script.stored = payload.clone();
        script.storedReference = script.reference.toBytes();
        script.storedLength = length;
        script.storedSha256 = sha256 == null ? null : sha256.clone();
        return script;
    }

    private static byte[] sha256(byte[] payload) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(payload);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String hex(byte[] value) {
        StringBuilder text = new StringBuilder(value.length * 2);
        for (byte item : value) {
            text.append(Character.forDigit((item >> 4) & 0xf, 16));
            text.append(Character.forDigit(item & 0xf, 16));
        }
        return text.toString();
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
        if (sql.startsWith("UPDATE")) {
            script.updates++;
        }
        byte[][] requested = new byte[1][];
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "setBytes" -> {
                    byte[] value = Arrays.copyOf((byte[]) args[1], ((byte[]) args[1]).length);
                    int index = (int) args[0];
                    if (insert && index == 1) {
                        script.boundReference = value;
                    }
                    if (insert && index == 2) {
                        script.boundPayload = value;
                    }
                    if (insert && index == 4) {
                        script.boundSha256 = value;
                    }
                    if (!insert && index == 1) {
                        requested[0] = value;
                    }
                    yield null;
                }
                case "setLong" -> {
                    if (insert && (int) args[0] == 3) {
                        script.boundLength = (Long) args[1];
                    }
                    yield null;
                }
                case "executeUpdate" -> {
                    if (script.insertFailure != null) {
                        throw script.insertFailure;
                    }
                    script.stored = script.boundPayload == null ? null : script.boundPayload.clone();
                    script.storedReference = script.boundReference == null ? null : script.boundReference.clone();
                    script.storedLength = script.boundLength;
                    script.storedSha256 = script.boundSha256 == null ? null : script.boundSha256.clone();
                    yield 1;
                }
                case "executeQuery" -> resultSet(script, requested[0], sql);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, handler);
    }

    private static ResultSet resultSet(Script script, byte[] requested, String sql) {
        boolean hit = script.stored != null && Arrays.equals(script.storedReference, requested);
        boolean[] consumed = new boolean[1];
        int[] lastColumn = new int[1];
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
                case "getBytes" -> {
                    lastColumn[0] = (int) args[0];
                    if (lastColumn[0] == 1) {
                        if (script.payloadNull) {
                            yield null;
                        }
                        yield script.stored.clone();
                    }
                    if (script.storedSha256 == null) {
                        yield null;
                    }
                    yield script.storedSha256.clone();
                }
                case "getLong" -> {
                    lastColumn[0] = (int) args[0];
                    yield script.storedLength == null ? 0L : script.storedLength;
                }
                case "wasNull" -> switch (lastColumn[0]) {
                    case 1 -> script.payloadNull;
                    case 2 -> script.storedLength == null;
                    case 3 -> script.storedSha256 == null;
                    default -> false;
                };
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName() + " " + sql);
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
        private int updates;
        private int commits;
        private int rollbacks;
        private SQLException getAutoCommitFailure;
        private SQLException disableAutoCommitFailure;
        private SQLException restoreFailure;
        private RawPayloadRef reference;
        private byte[] boundReference;
        private byte[] boundPayload;
        private Long boundLength;
        private byte[] boundSha256;
        private byte[] stored;
        private byte[] storedReference;
        private Long storedLength;
        private byte[] storedSha256;
        private boolean payloadNull;
        private SQLException insertFailure;
        private SQLException commitFailure;
        private SQLException rollbackFailure;
        private boolean failIfTouched;
    }
}
