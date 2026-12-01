package com.mtx.rdp.writer.ods;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawMessage;
import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsRawSaveResult;
import com.mtx.rdp.core.ods.OdsStatusResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

class MysqlOdsRawRepositoryTest {

    @Test
    void storesCompleteUtf8BodyAndDigest() {
        Script script = new Script();
        byte[] payload = "甲\n\"é".getBytes(StandardCharsets.UTF_8);
        OdsRawMessage message = message(payload, "evt-1", "store-1", "order.created");

        OdsRawSaveResult.Inserted inserted = assertInstanceOf(
                OdsRawSaveResult.Inserted.class, repository(script).insert(message));
        OdsRawReadResult.Found found = assertInstanceOf(
                OdsRawReadResult.Found.class, repository(script).findByIngestionId(message.ingestionId()));

        assertArrayEquals(payload, inserted.stored().payload());
        assertEquals(payload.length, found.stored().payloadByteLength());
        assertEquals(message.payloadSha256(), found.stored().payloadSha256());
        assertEquals(OdsRawMessage.FORMAT_UTF8, found.stored().payloadFormat());
        assertEquals(OdsIngestionStatus.BODY_STORED, found.stored().status());
        assertEquals(message.rawPayloadReference(), found.stored().rawPayloadReference());
    }

    @Test
    void sameSourceMessageKeepsStoredMetadataAndDifferentBodyConflicts() {
        Script script = new Script();
        MysqlOdsRawRepository repository = repository(script);
        OdsRawMessage first = message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created");
        repository.insert(first);

        OdsRawSaveResult.Existing existing = assertInstanceOf(
                OdsRawSaveResult.Existing.class, repository.insert(first));
        OdsRawSaveResult.Conflict metadata = assertInstanceOf(
                OdsRawSaveResult.Conflict.class,
                repository.insert(message(first.payload(), "evt-2", "store-2", "order.updated")));
        OdsRawSaveResult.Conflict body = assertInstanceOf(
                OdsRawSaveResult.Conflict.class,
                repository.insert(message("beta".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created")));

        assertEquals(first.ingestionId(), existing.stored().ingestionId());
        assertEquals("store-1", existing.stored().storeId());
        assertEquals("evt-1", existing.stored().sourceEventId());
        assertEquals(first.ingestionId(), metadata.ingestionId());
        assertEquals(first.ingestionId(), body.ingestionId());
        assertEquals("store-1", read(repository, first.ingestionId()).storeId());
        assertEquals(1, script.rows.size());
    }

    @Test
    void integrityViolationIsNotADuplicateEntry() {
        Script script = new Script();
        script.insertError = new SQLException("foreign key", "23000", 1452);

        OdsRawSaveResult result = repository(script).insert(message(
                "alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created"));

        assertInstanceOf(OdsRawSaveResult.DefiniteFailure.class, result);
        assertEquals(0, script.rows.size());
    }

    @Test
    void insertFailureIsDefiniteAndCommitFailureIsUnknown() {
        Script failed = new Script();
        failed.insertError = new SQLException("denied", "HY000", 1142);
        assertInstanceOf(OdsRawSaveResult.DefiniteFailure.class,
                repository(failed).insert(message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created")));
        assertEquals(0, failed.rows.size());

        Script unknown = new Script();
        unknown.commitError = new SQLException("commit");
        assertInstanceOf(OdsRawSaveResult.CommitUnknown.class,
                repository(unknown).insert(message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created")));
    }

    @Test
    void statusUpdateRequiresTheExpectedState() {
        Script script = new Script();
        MysqlOdsRawRepository repository = repository(script);
        OdsRawMessage message = message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created");
        repository.insert(message);

        assertInstanceOf(OdsStatusResult.Updated.class, repository.updateStatus(
                message.ingestionId(), OdsIngestionStatus.BODY_STORED, OdsIngestionStatus.INDEX_FAILED));
        assertInstanceOf(OdsStatusResult.DefiniteFailure.class, repository.updateStatus(
                message.ingestionId(), OdsIngestionStatus.BODY_STORED, OdsIngestionStatus.INDEXED));
        assertEquals(OdsIngestionStatus.INDEX_FAILED, read(repository, message.ingestionId()).status());
    }

    @Test
    void statusMovesOnlyAlongTheAllowedEdges() {
        assertEquals(OdsIngestionStatus.INDEXED, move(OdsIngestionStatus.BODY_STORED, OdsIngestionStatus.INDEXED));
        assertRejected(OdsIngestionStatus.INDEXED, OdsIngestionStatus.INDEX_FAILED);
        assertRejected(OdsIngestionStatus.INDEXED, OdsIngestionStatus.BODY_STORED);
        assertRejected(OdsIngestionStatus.INDEXED, OdsIngestionStatus.INDEX_UNKNOWN);

        assertEquals(OdsIngestionStatus.INDEX_FAILED, move(OdsIngestionStatus.BODY_STORED, OdsIngestionStatus.INDEX_FAILED));
        assertRejected(OdsIngestionStatus.INDEX_FAILED, OdsIngestionStatus.INDEX_FAILED);
        assertEquals(OdsIngestionStatus.INDEXED, move(OdsIngestionStatus.INDEX_FAILED, OdsIngestionStatus.INDEXED));

        assertEquals(OdsIngestionStatus.INDEX_UNKNOWN, move(OdsIngestionStatus.BODY_STORED, OdsIngestionStatus.INDEX_UNKNOWN));
        assertRejected(OdsIngestionStatus.INDEX_UNKNOWN, OdsIngestionStatus.INDEX_FAILED);
        assertRejected(OdsIngestionStatus.INDEX_UNKNOWN, OdsIngestionStatus.INDEXED);

        assertEquals(OdsIngestionStatus.INDEX_FAILED, move(OdsIngestionStatus.BODY_STORED, OdsIngestionStatus.INDEX_FAILED));
        assertEquals(OdsIngestionStatus.INDEX_UNKNOWN, move(OdsIngestionStatus.INDEX_FAILED, OdsIngestionStatus.INDEX_UNKNOWN));
    }

    @Test
    void readChecksDigestAndLengthAndDoesNotReplaceADamagedRow() {
        Script intact = new Script();
        MysqlOdsRawRepository intactRepository = repository(intact);
        OdsRawMessage message = message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created");
        intactRepository.insert(message);
        OdsStoredRaw found = read(intactRepository, message.ingestionId());
        assertArrayEquals(message.payload(), found.payload());
        assertEquals(message.payloadSha256(), found.payloadSha256());
        assertEquals(message.payloadByteLength(), found.payloadByteLength());

        Script digest = new Script();
        MysqlOdsRawRepository digestRepository = repository(digest);
        digestRepository.insert(message);
        digest.rows.get(0)[10] = "0".repeat(64);
        assertInstanceOf(OdsRawReadResult.Failed.class, digestRepository.findByIngestionId(message.ingestionId()));

        Script length = new Script();
        MysqlOdsRawRepository lengthRepository = repository(length);
        lengthRepository.insert(message);
        length.rows.get(0)[9] = message.payloadByteLength() + 1L;
        assertInstanceOf(OdsRawReadResult.Failed.class, lengthRepository.findByIngestionId(message.ingestionId()));

        Script damaged = new Script();
        MysqlOdsRawRepository damagedRepository = repository(damaged);
        damagedRepository.insert(message);
        byte[] body = (byte[]) damaged.rows.get(0)[11];
        byte[] damagedBody = body.clone();
        damagedBody[0] = (byte) (damagedBody[0] + 1);
        damaged.rows.get(0)[11] = damagedBody;
        OdsRawSaveResult reread = damagedRepository.insert(message);

        assertInstanceOf(OdsRawSaveResult.DefiniteFailure.class, reread);
        assertEquals(1, damaged.rows.size());
        assertArrayEquals(damagedBody, (byte[]) damaged.rows.get(0)[11]);
    }

    @Test
    void rejectsBusinessAndDevOnlySchemas() {
        Script script = new Script();
        assertThrows(IllegalArgumentException.class, () -> new MysqlOdsRawRepository(script.open(), "trade_flow", "ods_raw_message"));
        assertThrows(IllegalArgumentException.class,
                () -> new MysqlOdsRawRepository(script.open(), "mtx_rdp_dev_only", "ods_raw_message"));
    }

    private static OdsIngestionStatus move(OdsIngestionStatus expected, OdsIngestionStatus next) {
        Script script = new Script();
        MysqlOdsRawRepository repository = repository(script);
        OdsRawMessage message = message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created");
        repository.insert(message);
        if (expected != OdsIngestionStatus.BODY_STORED) {
            assertInstanceOf(OdsStatusResult.Updated.class, repository.updateStatus(
                    message.ingestionId(), OdsIngestionStatus.BODY_STORED, expected));
        }
        assertInstanceOf(OdsStatusResult.Updated.class, repository.updateStatus(message.ingestionId(), expected, next));
        return read(repository, message.ingestionId()).status();
    }

    private static void assertRejected(OdsIngestionStatus expected, OdsIngestionStatus next) {
        Script script = new Script();
        MysqlOdsRawRepository repository = repository(script);
        OdsRawMessage message = message("alpha".getBytes(StandardCharsets.UTF_8), "evt-1", "store-1", "order.created");
        repository.insert(message);
        if (expected != OdsIngestionStatus.BODY_STORED) {
            assertInstanceOf(OdsStatusResult.Updated.class, repository.updateStatus(
                    message.ingestionId(), OdsIngestionStatus.BODY_STORED, expected));
        }
        assertInstanceOf(OdsStatusResult.DefiniteFailure.class, repository.updateStatus(message.ingestionId(), expected, next));
        assertEquals(expected, read(repository, message.ingestionId()).status());
    }

    private static OdsStoredRaw read(MysqlOdsRawRepository repository, String ingestionId) {
        return assertInstanceOf(OdsRawReadResult.Found.class, repository.findByIngestionId(ingestionId)).stored();
    }

    private static MysqlOdsRawRepository repository(Script script) {
        return new MysqlOdsRawRepository(script.open(), "mtx_rdp_ods", "ods_raw_message");
    }

    private static OdsRawMessage message(byte[] payload, String eventId, String storeId, String messageType) {
        return new OdsRawMessage(
                "pos", "msg-1", eventId, storeId, messageType,
                Instant.parse("2026-12-01T02:03:04.005Z"), OdsRawMessage.FORMAT_UTF8, payload);
    }

    private static final class Script {

        private final List<Object[]> rows = new ArrayList<>();

        private SQLException insertError;

        private SQLException commitError;

        private Connection open() {
            AtomicBoolean autoCommit = new AtomicBoolean(true);
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getAutoCommit" -> autoCommit.get();
                        case "setAutoCommit" -> {
                            autoCommit.set((Boolean) args[0]);
                            yield null;
                        }
                        case "commit" -> {
                            if (commitError != null) {
                                throw commitError;
                            }
                            yield null;
                        }
                        case "rollback", "close" -> null;
                        case "prepareStatement" -> statement((String) args[0]);
                        default -> {
                            if (method.getDeclaringClass() == Object.class) {
                                yield System.identityHashCode(proxy);
                            }
                            throw new UnsupportedOperationException(method.getName());
                        }
                    });
        }

        private PreparedStatement statement(String sql) {
            Object[] bound = new Object[13];
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setString" -> {
                            bound[(Integer) args[0]] = args[1];
                            yield null;
                        }
                        case "setLong", "setBytes", "setTimestamp", "setQueryTimeout", "close" -> {
                            if ("setQueryTimeout".equals(method.getName()) || "close".equals(method.getName())) {
                                yield null;
                            }
                            bound[(Integer) args[0]] = args[1];
                            yield null;
                        }
                        case "executeUpdate" -> executeUpdate(sql, bound);
                        case "executeQuery" -> query(sql, bound);
                        default -> {
                            if (method.getDeclaringClass() == Object.class) {
                                yield System.identityHashCode(proxy);
                            }
                            throw new UnsupportedOperationException(method.getName());
                        }
                    });
        }

        private int executeUpdate(String sql, Object[] bound) throws SQLException {
            if (sql.startsWith("INSERT")) {
                if (insertError != null) {
                    throw insertError;
                }
                for (Object[] row : rows) {
                    if (row[2].equals(bound[2]) && row[3].equals(bound[3])) {
                        throw new SQLException("duplicate", "23000", 1062);
                    }
                }
                rows.add(Arrays.copyOf(bound, bound.length));
                return 1;
            }
            int updated = 0;
            for (Object[] row : rows) {
                if (row[1].equals(bound[2]) && row[12].equals(bound[3])) {
                    row[12] = bound[1];
                    updated++;
                }
            }
            return updated;
        }

        private ResultSet query(String sql, Object[] bound) {
            Object[] matched = null;
            for (Object[] row : rows) {
                boolean source = sql.contains("source_system") && row[2].equals(bound[1]) && row[3].equals(bound[2]);
                boolean byId = sql.contains("WHERE ingestion_id") && row[1].equals(bound[1]);
                if (source || byId) {
                    matched = row;
                    break;
                }
            }
            Object[] row = matched;
            AtomicBoolean consumed = new AtomicBoolean();
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "next" -> row != null && consumed.compareAndSet(false, true);
                        case "getString" -> row[(Integer) args[0]];
                        case "getBytes" -> row[(Integer) args[0]];
                        case "getLong" -> ((Number) row[(Integer) args[0]]).longValue();
                        case "getTimestamp" -> (Timestamp) row[(Integer) args[0]];
                        case "wasNull" -> false;
                        case "close" -> null;
                        default -> {
                            if (method.getDeclaringClass() == Object.class) {
                                yield System.identityHashCode(proxy);
                            }
                            throw new UnsupportedOperationException(method.getName());
                        }
                    });
        }
    }
}
