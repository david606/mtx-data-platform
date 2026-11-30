package com.mtx.rdp.worker.exec;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

/**
 * 从即将执行的 JDBC 连接读取目标。只调用该连接的元数据，不另开连接。
 */
final class DevOnlyJdbcTarget {

    private DevOnlyJdbcTarget() {
    }

    static DevOnlyExecLaunchGuard.Decision inspect(Connection connection) {
        if (connection == null) {
            return new DevOnlyExecLaunchGuard.Decision(false, "无法读取执行连接");
        }
        try {
            if (connection.isClosed()) {
                return new DevOnlyExecLaunchGuard.Decision(false, "连接已关闭");
            }
        } catch (SQLException exception) {
            return new DevOnlyExecLaunchGuard.Decision(false, "无法读取连接是否关闭");
        }
        String catalog;
        try {
            catalog = connection.getCatalog();
        } catch (SQLException exception) {
            return new DevOnlyExecLaunchGuard.Decision(false, "无法读取连接 catalog");
        }
        String url;
        try {
            DatabaseMetaData metadata = connection.getMetaData();
            if (metadata == null) {
                return new DevOnlyExecLaunchGuard.Decision(false, "无法读取连接元数据");
            }
            url = metadata.getURL();
        } catch (SQLException exception) {
            return new DevOnlyExecLaunchGuard.Decision(false, "无法读取 JDBC URL");
        }
        DevOnlyJdbcUrl.Parsed parsed = DevOnlyJdbcUrl.read(url);
        if (!parsed.understood()) {
            return new DevOnlyExecLaunchGuard.Decision(false, parsed.reason());
        }
        if (!isLoopback(parsed.host())) {
            return new DevOnlyExecLaunchGuard.Decision(false, "JDBC URL 主机不是本机回环地址");
        }
        if (parsed.port() != DevOnlyExecLaunchGuard.LOCAL_PORT) {
            return new DevOnlyExecLaunchGuard.Decision(false, "JDBC URL 端口不是 3306");
        }
        if (catalog == null || catalog.isBlank()) {
            return new DevOnlyExecLaunchGuard.Decision(false, "catalog 为空");
        }
        if (!catalog.equals(parsed.database())) {
            return new DevOnlyExecLaunchGuard.Decision(false, "JDBC URL 的数据库与 catalog 不一致");
        }
        if (!DevOnlyExecLaunchGuard.DATABASE.equals(catalog)) {
            return new DevOnlyExecLaunchGuard.Decision(false, "数据库不是 mtx_rdp_dev_only");
        }
        return new DevOnlyExecLaunchGuard.Decision(true, "执行连接指向本机 DEV_ONLY 库");
    }

    private static boolean isLoopback(String host) {
        return "127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host);
    }
}
