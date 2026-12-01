package com.mtx.rdp.writer.payload;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import com.mtx.rdp.core.payload.RawPayloadStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.regex.Pattern;

/**
 * 用 JDBC 二进制绑定保存和读取原文。
 * <pre>
 * 1. 表名由调用方传入。本类不提供正式库名或正式表名。
 * 2. 同一条 INSERT 写入 raw_payload_ref、payload_bytes、payload_length 和 payload_sha256。
 *    不建表，不改表，不删除，也不用 UPDATE 补写摘要。
 * 3. 长度和 SHA-256 在接触数据库之前，用即将写入的字节副本计算。计算失败则不写入。
 * 4. 只接受 autoCommit 为 true 的连接，并只管理这一次保存自己的事务。
 * 5. 不提交、不回滚、不改写调用方已经开始的事务。
 * 6. 插入失败且回滚成功是明确失败。提交抛错，或写失败后回滚也失败，都是提交结果未知。
 * 7. 提交或回滚结果未知后，不再访问该连接。连接不可复用，但本类不关闭调用方的连接。
 * 8. 不自动重试。主键冲突不覆盖已有正文或摘要。不根据随后的查询推断上一次提交已经回滚。
 * 9. 通用 read 仍只返回正文。DEV_ONLY 完整性读取用另一条 SELECT 一次取回三列。
 * 10. 本类不打开连接，也不在启动时连接数据库。
 * </pre>
 */
public final class MysqlRawPayloadStore implements RawPayloadStore, DevOnlyRawPayloadIntegrityReader {

    private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private static final String REFERENCE_COLUMN = "raw_payload_ref";

    private static final String PAYLOAD_COLUMN = "payload_bytes";

    private static final String LENGTH_COLUMN = "payload_length";

    private static final String SHA256_COLUMN = "payload_sha256";

    private static final String DIGEST_ALGORITHM = "SHA-256";

    private static final int REFERENCE_LENGTH = 16;

    private static final int SHA256_LENGTH = 32;

    private static final String NULL_PAYLOAD = "未提供原始字节";

    private static final String DIGEST_FAILED = "摘要计算失败";

    private final Connection connection;

    private final String tableName;

    private final RawPayloadDigester digester;

    public MysqlRawPayloadStore(Connection connection, String tableName) {
        this(connection, tableName, MysqlRawPayloadStore::sha256);
    }

    MysqlRawPayloadStore(Connection connection, String tableName, RawPayloadDigester digester) {
        if (connection == null) {
            throw new IllegalArgumentException("数据库连接不能为空");
        }
        if (tableName == null || !TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("表名必须是调用方给出的简单标识");
        }
        if (digester == null) {
            throw new IllegalArgumentException("摘要计算不能为空");
        }
        this.connection = connection;
        this.tableName = tableName;
        this.digester = digester;
    }

    /**
     * 测试可以替换摘要计算。生产构造使用 JDK SHA-256。
     */
    @FunctionalInterface
    interface RawPayloadDigester {

        byte[] digest(byte[] payload);
    }

    @Override
    public RawPayloadSaveResult save(byte[] payload) {
        if (payload == null) {
            return RawPayloadSaveResult.definiteFailure(NULL_PAYLOAD);
        }
        byte[] body = payload.clone();
        byte[] sha256;
        try {
            sha256 = digester.digest(body);
        } catch (RuntimeException exception) {
            return RawPayloadSaveResult.definiteFailure(DIGEST_FAILED);
        }
        if (sha256 == null || sha256.length != SHA256_LENGTH) {
            return RawPayloadSaveResult.definiteFailure(DIGEST_FAILED);
        }
        sha256 = sha256.clone();
        RawPayloadRef reference = RawPayloadRef.generate();
        byte[] referenceBytes = reference.toBytes();
        if (referenceBytes.length != REFERENCE_LENGTH) {
            return RawPayloadSaveResult.definiteFailure("引用长度不是 16 字节");
        }
        boolean autoCommit;
        try {
            autoCommit = connection.getAutoCommit();
        } catch (SQLException exception) {
            return discard(describe("无法读取连接事务状态，连接不可继续复用", exception));
        }
        if (!autoCommit) {
            return RawPayloadSaveResult.definiteFailure("连接已有未提交事务，本次保存不接管");
        }
        try {
            connection.setAutoCommit(false);
        } catch (SQLException exception) {
            return discard(describe("未能开始本次保存事务，连接不可继续复用", exception));
        }
        WriteStep written = insert(reference, referenceBytes, body, sha256);
        if (written instanceof WriteStep.Uncertain uncertain) {
            return RawPayloadSaveResult.commitUnknown(uncertain.detail());
        }
        if (written instanceof WriteStep.RolledBack rolledBack) {
            return finishDefiniteFailure(rolledBack.detail());
        }
        try {
            connection.commit();
        } catch (SQLException exception) {
            return RawPayloadSaveResult.commitUnknown(
                    describe("提交结果未知，连接不可继续复用", exception));
        }
        return finishAccepted(reference);
    }

    @Override
    public RawPayloadReadResult read(RawPayloadRef reference) {
        if (reference == null) {
            return RawPayloadReadResult.failed("引用不能为空");
        }
        byte[] referenceBytes = reference.toBytes();
        if (referenceBytes.length != REFERENCE_LENGTH) {
            return RawPayloadReadResult.failed("引用长度不是 16 字节");
        }
        String sql = "SELECT " + PAYLOAD_COLUMN + " FROM " + tableName + " WHERE " + REFERENCE_COLUMN + " = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, referenceBytes);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return RawPayloadReadResult.missing();
                }
                byte[] payload = rows.getBytes(1);
                if (payload == null) {
                    return RawPayloadReadResult.failed("读回正文为空");
                }
                if (rows.next()) {
                    return RawPayloadReadResult.failed("同一引用读到多行");
                }
                return RawPayloadReadResult.found(payload);
            }
        } catch (SQLException exception) {
            return RawPayloadReadResult.failed("按引用读取失败");
        }
    }

    @Override
    public DevOnlyRawPayloadIntegrity readIntegrity(RawPayloadRef reference) {
        if (reference == null) {
            return DevOnlyRawPayloadIntegrity.unreadable("引用不能为空");
        }
        byte[] referenceBytes = reference.toBytes();
        if (referenceBytes.length != REFERENCE_LENGTH) {
            return DevOnlyRawPayloadIntegrity.unreadable("引用长度不是 16 字节");
        }
        String sql = "SELECT " + PAYLOAD_COLUMN + ", " + LENGTH_COLUMN + ", " + SHA256_COLUMN
                + " FROM " + tableName + " WHERE " + REFERENCE_COLUMN + " = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, referenceBytes);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return DevOnlyRawPayloadIntegrity.absent();
                }
                byte[] payload = rows.getBytes(1);
                boolean payloadNull = payload == null || rows.wasNull();
                long storedLength = rows.getLong(2);
                boolean lengthNull = rows.wasNull();
                byte[] storedSha256 = rows.getBytes(3);
                boolean sha256Null = storedSha256 == null || rows.wasNull();
                if (rows.next()) {
                    return DevOnlyRawPayloadIntegrity.unreadable("同一引用读到多行");
                }
                if (payloadNull) {
                    return DevOnlyRawPayloadIntegrity.unreadable("正文无法读取");
                }
                return DevOnlyRawPayloadIntegrity.present(
                        payload, lengthNull ? null : storedLength, sha256Null ? null : storedSha256);
            }
        } catch (SQLException exception) {
            return DevOnlyRawPayloadIntegrity.unreadable("按引用读取失败");
        }
    }

    private WriteStep insert(RawPayloadRef reference, byte[] referenceBytes, byte[] body, byte[] sha256) {
        String sql = "INSERT INTO " + tableName + " ("
                + REFERENCE_COLUMN + ", " + PAYLOAD_COLUMN + ", " + LENGTH_COLUMN + ", " + SHA256_COLUMN
                + ") VALUES (?, ?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, referenceBytes);
            statement.setBytes(2, body);
            statement.setLong(3, body.length);
            statement.setBytes(4, sha256);
            if (statement.executeUpdate() != 1) {
                return rollbackAfterWriteFailure("保存没有写入恰好一行");
            }
            return new WriteStep.Wrote(reference);
        } catch (SQLException exception) {
            return rollbackAfterWriteFailure(describe("保存失败", exception));
        }
    }

    private static byte[] sha256(byte[] payload) {
        try {
            return MessageDigest.getInstance(DIGEST_ALGORITHM).digest(payload);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(DIGEST_FAILED, exception);
        }
    }

    private WriteStep rollbackAfterWriteFailure(String detail) {
        try {
            connection.rollback();
            return new WriteStep.RolledBack(detail);
        } catch (SQLException exception) {
            return new WriteStep.Uncertain(describe("回滚失败，提交结果未知，连接不可继续复用", exception));
        }
    }

    private RawPayloadSaveResult finishAccepted(RawPayloadRef reference) {
        if (restoreAutoCommit()) {
            return RawPayloadSaveResult.accepted(reference);
        }
        return RawPayloadSaveResult.accepted(reference, false);
    }

    private RawPayloadSaveResult finishDefiniteFailure(String detail) {
        if (restoreAutoCommit()) {
            return RawPayloadSaveResult.definiteFailure(detail);
        }
        return RawPayloadSaveResult.definiteFailure(detail, false);
    }

    private boolean restoreAutoCommit() {
        try {
            connection.setAutoCommit(true);
            return true;
        } catch (SQLException exception) {
            return false;
        }
    }

    private static RawPayloadSaveResult discard(String detail) {
        return RawPayloadSaveResult.definiteFailure(detail, false);
    }

    private static String describe(String detail, SQLException exception) {
        String state = exception.getSQLState();
        if (state == null || state.isBlank()) {
            state = "无";
        }
        String text = exceptionText(exception);
        String described = detail + "，SQLState=" + state + "，错误码=" + exception.getErrorCode();
        if (text.isEmpty()) {
            return described;
        }
        return described + "，" + text;
    }

    private static String exceptionText(Throwable exception) {
        String message = exception.getMessage();
        if ((message == null || message.isBlank()) && exception.getCause() != null) {
            message = exception.getCause().getMessage();
        }
        if (message == null || message.isBlank()) {
            return "";
        }
        String compact = message.replaceAll("\\s+", " ").trim();
        return compact.length() <= 180 ? compact : compact.substring(0, 180);
    }

    private sealed interface WriteStep permits WriteStep.Wrote, WriteStep.RolledBack, WriteStep.Uncertain {

        record Wrote(RawPayloadRef reference) implements WriteStep {
        }

        record RolledBack(String detail) implements WriteStep {
        }

        record Uncertain(String detail) implements WriteStep {
        }
    }
}
