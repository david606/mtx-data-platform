package com.mtx.rdp.writer.ods;

import com.mtx.rdp.core.ods.OdsIngestionId;
import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawMessage;
import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsRawRepository;
import com.mtx.rdp.core.ods.OdsRawSaveResult;
import com.mtx.rdp.core.ods.OdsStatusResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 把 ODS 原文写入调用方指定的 MySQL V2 schema。
 * <pre>
 * 1. 不建库，不建表，不使用 root，也不接受业务库和 DEV_ONLY 库。
 * 2. 同一条 INSERT 写入正文、长度、格式和 SHA-256。摘要在写入前重算，不一致则不写。
 * 3. 来源系统加来源消息号冲突时不覆盖。正文和索引元数据都一致才返回已有行，否则返回冲突。
 * 4. 插入失败且回滚成功是明确失败。提交或回滚失败是结果未知，之后不再访问该连接。
 * 5. 状态更新只改一行，必须匹配当前状态，并且只接受允许的迁移。相同状态不是迁移。
 * </pre>
 */
public final class MysqlOdsRawRepository implements OdsRawRepository {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private static final Set<String> DENIED_SCHEMAS = Set.of(
            "trade_warehouse",
            "trade_flow",
            "trade_analytics",
            "mysql",
            "information_schema",
            "performance_schema",
            "sys",
            "mtx_rdp_dev_only");

    private static final int DUPLICATE_ENTRY = 1062;

    private static final int DUPLICATE_ENTRY_WITH_KEY_NAME = 1586;

    private static final String DIGEST_ALGORITHM = "SHA-256";

    private static final String BODY_STORED = OdsIngestionStatus.BODY_STORED.name();

    private final Connection connection;

    private final String schemaName;

    private final String tableName;

    private final String insertSql;

    private final String selectBySourceSql;

    private final String selectByIdSql;

    private final String updateStatusSql;

    private boolean closed;

    public MysqlOdsRawRepository(Connection connection, String schemaName, String tableName) {
        if (connection == null) {
            throw new IllegalArgumentException("数据库连接不能为空");
        }
        this.schemaName = requireSchema(schemaName);
        this.tableName = requireIdentifier(tableName, "表名无效");
        this.connection = connection;
        String qualified = this.schemaName + "." + this.tableName;
        this.insertSql = "INSERT INTO " + qualified + " ("
                + "ingestion_id, source_system, source_message_id, source_event_id, store_id, message_type, "
                + "received_at, payload_format, payload_byte_length, payload_sha256, payload_body, ingestion_status"
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        this.selectBySourceSql = "SELECT ingestion_id, source_system, source_message_id, source_event_id, store_id, "
                + "message_type, received_at, payload_format, payload_byte_length, payload_sha256, payload_body, "
                + "ingestion_status FROM " + qualified + " WHERE source_system = ? AND source_message_id = ?";
        this.selectByIdSql = "SELECT ingestion_id, source_system, source_message_id, source_event_id, store_id, "
                + "message_type, received_at, payload_format, payload_byte_length, payload_sha256, payload_body, "
                + "ingestion_status FROM " + qualified + " WHERE ingestion_id = ?";
        this.updateStatusSql = "UPDATE " + qualified
                + " SET ingestion_status = ? WHERE ingestion_id = ? AND ingestion_status = ?";
    }

    @Override
    public OdsRawSaveResult insert(OdsRawMessage message) {
        if (message == null) {
            return new OdsRawSaveResult.DefiniteFailure("原文消息不能为空");
        }
        if (closed) {
            return new OdsRawSaveResult.CommitUnknown("连接已关闭，提交结果未知");
        }
        byte[] payload = message.payload();
        String actualSha = sha256(payload);
        if (!actualSha.equals(message.payloadSha256()) || payload.length != message.payloadByteLength()) {
            return new OdsRawSaveResult.DefiniteFailure("原文摘要与正文不一致");
        }
        if (!begin()) {
            return new OdsRawSaveResult.CommitUnknown("未能开始原文事务，提交结果未知");
        }
        try {
            insertRow(message, payload);
        } catch (SQLException exception) {
            if (isDuplicateEntry(exception)) {
                if (!rollback()) {
                    return new OdsRawSaveResult.CommitUnknown("重复消息回滚失败，提交结果未知");
                }
                return readDuplicate(message, payload);
            }
            if (!rollback()) {
                return new OdsRawSaveResult.CommitUnknown("原文写入失败且回滚失败，提交结果未知");
            }
            return new OdsRawSaveResult.DefiniteFailure("原文写入失败");
        }
        if (!commit()) {
            return new OdsRawSaveResult.CommitUnknown("原文提交结果未知");
        }
        return new OdsRawSaveResult.Inserted(stored(message, payload, OdsIngestionStatus.BODY_STORED));
    }

    @Override
    public OdsStatusResult updateStatus(String ingestionId, OdsIngestionStatus expected, OdsIngestionStatus next) {
        if (!OdsIngestionId.matches(ingestionId) || expected == null || !expected.allowsTransitionTo(next)) {
            return new OdsStatusResult.DefiniteFailure("原文状态不允许这样迁移");
        }
        if (closed) {
            return new OdsStatusResult.CommitUnknown("连接已关闭，状态提交结果未知");
        }
        if (!begin()) {
            return new OdsStatusResult.CommitUnknown("未能开始状态事务，提交结果未知");
        }
        try (PreparedStatement statement = connection.prepareStatement(updateStatusSql)) {
            statement.setString(1, next.name());
            statement.setString(2, ingestionId);
            statement.setString(3, expected.name());
            if (statement.executeUpdate() != 1) {
                if (!rollback()) {
                    return new OdsStatusResult.CommitUnknown("状态更新回滚失败，提交结果未知");
                }
                return new OdsStatusResult.DefiniteFailure("原文状态已变化，本次不改写");
            }
        } catch (SQLException exception) {
            if (!rollback()) {
                return new OdsStatusResult.CommitUnknown("状态更新失败且回滚失败，提交结果未知");
            }
            return new OdsStatusResult.DefiniteFailure("状态更新失败");
        }
        if (!commit()) {
            return new OdsStatusResult.CommitUnknown("状态提交结果未知");
        }
        return new OdsStatusResult.Updated(next);
    }

    @Override
    public OdsRawReadResult findByIngestionId(String ingestionId) {
        if (!OdsIngestionId.matches(ingestionId)) {
            return new OdsRawReadResult.Failed("摄取身份无效");
        }
        if (closed) {
            return new OdsRawReadResult.Failed("连接已关闭");
        }
        try {
            if (!connection.getAutoCommit()) {
                return new OdsRawReadResult.Failed("连接已有未提交事务，本次读取不接管");
            }
            try (PreparedStatement statement = connection.prepareStatement(selectByIdSql)) {
                statement.setString(1, ingestionId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return new OdsRawReadResult.Absent(ingestionId);
                    }
                    OdsStoredRaw stored = readRow(rows);
                    if (rows.next()) {
                        return new OdsRawReadResult.Failed("同一个摄取身份读到多行");
                    }
                    return new OdsRawReadResult.Found(stored);
                }
            }
        } catch (StoredRawIntegrityException exception) {
            return new OdsRawReadResult.Failed("已保存原文与摘要不一致");
        } catch (SQLException exception) {
            return new OdsRawReadResult.Failed("按摄取身份读取失败");
        } catch (IllegalArgumentException exception) {
            return new OdsRawReadResult.Failed("已保存原文无法读取");
        }
    }

    private void insertRow(OdsRawMessage message, byte[] payload) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(insertSql)) {
            statement.setString(1, message.ingestionId());
            statement.setString(2, message.sourceSystem());
            statement.setString(3, message.sourceMessageId());
            statement.setString(4, message.sourceEventId());
            statement.setString(5, message.storeId());
            statement.setString(6, message.messageType());
            statement.setTimestamp(7, Timestamp.from(message.receivedAt()));
            statement.setString(8, message.payloadFormat());
            statement.setLong(9, payload.length);
            statement.setString(10, message.payloadSha256());
            statement.setBytes(11, payload);
            statement.setString(12, BODY_STORED);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("原文没有写入恰好一行");
            }
        }
    }

    private OdsRawSaveResult readDuplicate(OdsRawMessage message, byte[] payload) {
        if (!restoreAutoCommit()) {
            return new OdsRawSaveResult.CommitUnknown("重复消息读取前无法恢复自动提交");
        }
        try (PreparedStatement statement = connection.prepareStatement(selectBySourceSql)) {
            statement.setString(1, message.sourceSystem());
            statement.setString(2, message.sourceMessageId());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return new OdsRawSaveResult.CommitUnknown("重复消息未能读回已有正文，提交结果未知");
                }
                OdsStoredRaw stored = readRow(rows);
                if (rows.next()) {
                    return new OdsRawSaveResult.DefiniteFailure("同一个来源消息读到多行");
                }
                if (!stored.payloadSha256().equals(message.payloadSha256()) || !Arrays.equals(stored.payload(), payload)) {
                    return new OdsRawSaveResult.Conflict(message.ingestionId(), "同一个来源消息的正文摘要不一致");
                }
                if (!stored.sameBodyAndIndexMetadata(message)) {
                    return new OdsRawSaveResult.Conflict(message.ingestionId(), "同一个来源消息的索引元数据不一致");
                }
                return new OdsRawSaveResult.Existing(stored);
            }
        } catch (StoredRawIntegrityException exception) {
            return new OdsRawSaveResult.DefiniteFailure("已保存原文与摘要不一致，本次不覆盖");
        } catch (SQLException exception) {
            return new OdsRawSaveResult.CommitUnknown("重复消息读取失败，提交结果未知");
        } catch (IllegalArgumentException exception) {
            return new OdsRawSaveResult.CommitUnknown("已有原文无法读取，提交结果未知");
        }
    }

    private static OdsStoredRaw stored(OdsRawMessage message, byte[] payload, OdsIngestionStatus status) {
        return new OdsStoredRaw(
                message.ingestionId(),
                message.sourceSystem(),
                message.sourceMessageId(),
                message.sourceEventId(),
                message.storeId(),
                message.messageType(),
                message.receivedAt(),
                message.payloadFormat(),
                payload.length,
                message.payloadSha256(),
                payload,
                message.rawPayloadReference(),
                status);
    }

    private static OdsStoredRaw readRow(ResultSet rows) throws SQLException {
        byte[] payload = rows.getBytes(11);
        Timestamp receivedAt = rows.getTimestamp(7);
        if (payload == null || receivedAt == null) {
            throw new SQLException("原文正文或接收时间为空");
        }
        long length = rows.getLong(9);
        String digest = rows.getString(10);
        if (digest == null || length != payload.length || length > Integer.MAX_VALUE || !sha256(payload).equals(digest)) {
            throw new StoredRawIntegrityException("原文长度或摘要与正文不一致");
        }
        return new OdsStoredRaw(
                rows.getString(1),
                rows.getString(2),
                rows.getString(3),
                rows.getString(4),
                rows.getString(5),
                rows.getString(6),
                receivedAt.toInstant(),
                rows.getString(8),
                payload.length,
                rows.getString(10),
                payload,
                "ods-raw:" + rows.getString(1),
                OdsIngestionStatus.parse(rows.getString(12)));
    }

    private boolean begin() {
        try {
            if (!connection.getAutoCommit()) {
                closed = true;
                return false;
            }
            connection.setAutoCommit(false);
            return true;
        } catch (SQLException exception) {
            closed = true;
            return false;
        }
    }

    private boolean commit() {
        try {
            connection.commit();
            return restoreAutoCommit();
        } catch (SQLException exception) {
            closed = true;
            return false;
        }
    }

    private boolean rollback() {
        try {
            connection.rollback();
            return restoreAutoCommit();
        } catch (SQLException exception) {
            closed = true;
            return false;
        }
    }

    private boolean restoreAutoCommit() {
        try {
            connection.setAutoCommit(true);
            return true;
        } catch (SQLException exception) {
            closed = true;
            return false;
        }
    }

    private static boolean isDuplicateEntry(SQLException exception) {
        int code = exception.getErrorCode();
        return code == DUPLICATE_ENTRY || code == DUPLICATE_ENTRY_WITH_KEY_NAME;
    }

    private static String sha256(byte[] payload) {
        try {
            byte[] digest = MessageDigest.getInstance(DIGEST_ALGORITHM).digest(payload);
            StringBuilder text = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                text.append(Character.forDigit((item >> 4) & 0xf, 16));
                text.append(Character.forDigit(item & 0xf, 16));
            }
            return text.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private static String requireSchema(String schemaName) {
        String schema = requireIdentifier(schemaName, "库名无效");
        if (DENIED_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("ODS 原文库不被允许");
        }
        return schema;
    }

    private static final class StoredRawIntegrityException extends SQLException {

        private StoredRawIntegrityException(String message) {
            super(message);
        }
    }

    private static String requireIdentifier(String value, String message) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }
}
