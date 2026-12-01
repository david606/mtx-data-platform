package com.mtx.rdp.worker.ods;

import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.DorisState;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.IndexView;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * 用 ODS 索引账号查询本次 ingestion_id。权限不足时返回拒绝，不改用其他账号。
 */
final class CompanyOdsIndexProbe {

    static final int PERMISSION_DENIED = 1105;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_]+");

    private CompanyOdsIndexProbe() {
    }

    static CompanyOdsAcceptance.DorisState stateOf(Read read) {
        if (read instanceof One) {
            return DorisState.ONE;
        }
        if (read instanceof Empty) {
            return DorisState.EMPTY;
        }
        if (read instanceof Duplicate) {
            return DorisState.DUPLICATE;
        }
        if (read instanceof PermissionDenied) {
            return DorisState.PERMISSION_DENIED;
        }
        return DorisState.FAILED;
    }

    static Read query(OdsIngestionProperties properties, String ingestionId) {
        if (!IDENTIFIER.matcher(properties.getDorisDatabase()).matches()
                || !IDENTIFIER.matcher(properties.getIndexTable()).matches()) {
            return new Failed(0, "");
        }
        String sql = "SELECT ingestion_id, source_system, source_message_id, source_event_id, store_id, "
                + "message_type, received_at, payload_format, payload_byte_length, payload_sha256, "
                + "raw_payload_reference, ingestion_status FROM "
                + properties.getDorisDatabase() + "." + properties.getIndexTable()
                + " WHERE ingestion_id = ?";
        try (Connection connection = open(properties);
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ingestionId);
            try (ResultSet rows = statement.executeQuery()) {
                List<IndexView> found = new ArrayList<>();
                while (rows.next()) {
                    found.add(readRow(rows));
                }
                if (found.isEmpty()) {
                    return new Empty();
                }
                if (found.size() > 1) {
                    return new Duplicate(found.size());
                }
                return new One(found.get(0));
            }
        } catch (SQLException exception) {
            if (exception.getErrorCode() == PERMISSION_DENIED) {
                return new PermissionDenied(exception.getErrorCode());
            }
            return new Failed(exception.getErrorCode(), exception.getSQLState());
        }
    }

    private static Connection open(OdsIngestionProperties properties) throws SQLException {
        String host = "::1".equals(properties.getDorisFeHost()) ? "[::1]" : properties.getDorisFeHost();
        String url = "jdbc:mysql://" + host + ":" + properties.getDorisFeQueryPort() + "/"
                + properties.getDorisDatabase()
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC";
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException exception) {
            throw new SQLException("Doris 查询驱动不可用", exception);
        }
        Properties client = new Properties();
        client.setProperty("user", properties.getDorisUsername());
        client.setProperty("password", properties.getDorisPassword());
        client.setProperty("connectTimeout", Long.toString(properties.getDorisRequestTimeout().toMillis()));
        client.setProperty("socketTimeout", Long.toString(properties.getDorisRequestTimeout().toMillis()));
        return DriverManager.getConnection(url, client);
    }

    private static IndexView readRow(ResultSet rows) throws SQLException {
        Timestamp receivedAt = rows.getTimestamp("received_at");
        long received = receivedAt == null ? -1L : receivedAt.toInstant().toEpochMilli();
        return new IndexView(
                rows.getString("ingestion_id"),
                rows.getString("source_system"),
                rows.getString("source_message_id"),
                rows.getString("source_event_id"),
                rows.getString("store_id"),
                rows.getString("message_type"),
                received,
                rows.getString("payload_format"),
                rows.getInt("payload_byte_length"),
                rows.getString("payload_sha256"),
                rows.getString("raw_payload_reference"),
                rows.getString("ingestion_status"));
    }

    sealed interface Read permits One, Empty, Duplicate, PermissionDenied, Failed {
    }

    record One(IndexView row) implements Read {
    }

    record Empty() implements Read {
    }

    record Duplicate(int count) implements Read {
    }

    record PermissionDenied(int code) implements Read {
    }

    record Failed(int code, String state) implements Read {
    }
}
