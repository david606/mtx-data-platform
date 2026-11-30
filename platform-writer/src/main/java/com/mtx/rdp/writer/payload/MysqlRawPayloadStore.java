package com.mtx.rdp.writer.payload;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import com.mtx.rdp.core.payload.RawPayloadStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.regex.Pattern;

/**
 * 用 JDBC 二进制绑定保存和读取原文。
 * <pre>
 * 1. 表名由调用方传入。本类不提供正式库名或正式表名。
 * 2. 只写入 raw_payload_ref 与 payload_bytes。不建表，不改表，不删除。
 * 3. 插入失败且回滚成功是明确失败。提交抛错，或写失败后回滚也失败，都是提交结果未知。
 * 4. 不自动重试。不根据随后的查询推断上一次提交已经回滚。
 * 5. 连接由调用方持有。本类不打开连接，也不在启动时连接数据库。
 * </pre>
 */
public final class MysqlRawPayloadStore implements RawPayloadStore {

    private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private static final String REFERENCE_COLUMN = "raw_payload_ref";

    private static final String PAYLOAD_COLUMN = "payload_bytes";

    private static final int REFERENCE_LENGTH = 16;

    private static final String NULL_PAYLOAD = "未提供原始字节";

    private final Connection connection;

    private final String tableName;

    public MysqlRawPayloadStore(Connection connection, String tableName) {
        if (connection == null) {
            throw new IllegalArgumentException("数据库连接不能为空");
        }
        if (tableName == null || !TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("表名必须是调用方给出的简单标识");
        }
        this.connection = connection;
        this.tableName = tableName;
    }

    @Override
    public RawPayloadSaveResult save(byte[] payload) {
        if (payload == null) {
            return RawPayloadSaveResult.definiteFailure(NULL_PAYLOAD);
        }
        byte[] body = payload.clone();
        RawPayloadRef reference = RawPayloadRef.generate();
        byte[] referenceBytes = reference.toBytes();
        if (referenceBytes.length != REFERENCE_LENGTH) {
            return RawPayloadSaveResult.definiteFailure("引用长度不是 16 字节");
        }
        boolean previousAutoCommit;
        try {
            previousAutoCommit = connection.getAutoCommit();
        } catch (SQLException exception) {
            return RawPayloadSaveResult.commitUnknown("无法确认当前事务状态");
        }
        try {
            connection.setAutoCommit(false);
        } catch (SQLException exception) {
            return RawPayloadSaveResult.definiteFailure("未能开始保存事务");
        }
        try {
            RawPayloadSaveResult inserted = insert(reference, referenceBytes, body);
            if (!(inserted instanceof RawPayloadSaveResult.Accepted)) {
                return inserted;
            }
            try {
                connection.commit();
            } catch (SQLException exception) {
                return RawPayloadSaveResult.commitUnknown("提交结果未知");
            }
            return inserted;
        } finally {
            restoreAutoCommit(previousAutoCommit);
        }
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

    private RawPayloadSaveResult insert(RawPayloadRef reference, byte[] referenceBytes, byte[] body) {
        String sql = "INSERT INTO " + tableName + " (" + REFERENCE_COLUMN + ", " + PAYLOAD_COLUMN + ") VALUES (?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, referenceBytes);
            statement.setBytes(2, body);
            if (statement.executeUpdate() != 1) {
                return rollbackAfterWriteFailure("保存没有写入恰好一行");
            }
            return RawPayloadSaveResult.accepted(reference);
        } catch (SQLException exception) {
            return rollbackAfterWriteFailure("保存失败");
        }
    }

    private RawPayloadSaveResult rollbackAfterWriteFailure(String detail) {
        try {
            connection.rollback();
            return RawPayloadSaveResult.definiteFailure(detail);
        } catch (SQLException exception) {
            return RawPayloadSaveResult.commitUnknown("回滚失败，提交结果未知");
        }
    }

    private void restoreAutoCommit(boolean previousAutoCommit) {
        try {
            connection.setAutoCommit(previousAutoCommit);
        } catch (SQLException exception) {
            // 提交已经返回，或结果已经分类。恢复自动提交失败不改写该结果。
        }
    }
}
