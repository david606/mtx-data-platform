package com.mtx.rdp.worker.devonly;

import java.util.Map;

/**
 * 本机 DEV_ONLY 原文探针的连接参数。口令只来自调用方环境，不写进代码。
 * <pre>
 * 1. 必须显式打开 MTX_RDP_DEV_PAYLOAD_PROBE=true。
 * 2. 只接受回环地址，拒绝公司环境和任何非本机地址。
 * 3. 数据库只能是 mtx_rdp_dev_only。
 * </pre>
 */
public final class DevOnlyRawPayloadProbeSettings {

    public static final String ENABLED = "MTX_RDP_DEV_PAYLOAD_PROBE";

    public static final String TABLE = "dev_only_raw_payload_probe";

    private final String host;

    private final int port;

    private final String database;

    private final String user;

    private final String password;

    public DevOnlyRawPayloadProbeSettings(String host, int port, String database, String user, String password) {
        if (!"127.0.0.1".equals(host) && !"localhost".equals(host) && !"::1".equals(host)) {
            throw new IllegalArgumentException("原文探针只允许本机回环地址");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("MySQL 端口无效");
        }
        this.host = host;
        this.port = port;
        this.database = DevOnlyDatabaseName.require(database);
        if (user == null || user.isBlank() || "root".equalsIgnoreCase(user)) {
            throw new IllegalArgumentException("MySQL 应用账号不能为空，也不能使用 root");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("MySQL 密码不能为空");
        }
        this.user = user;
        this.password = password;
    }

    public static DevOnlyRawPayloadProbeSettings from(Map<String, String> environment) {
        if (!"true".equals(environment.get(ENABLED))) {
            throw new IllegalArgumentException("原文探针未显式打开");
        }
        return new DevOnlyRawPayloadProbeSettings(
                required(environment, "MTX_RDP_DEV_MYSQL_HOST"),
                integer(environment, "MTX_RDP_DEV_MYSQL_PORT"),
                value(environment, "MTX_RDP_DEV_MYSQL_DATABASE", DevOnlyDatabaseName.NAME),
                required(environment, "MTX_RDP_DEV_MYSQL_USER"),
                required(environment, "MTX_RDP_DEV_MYSQL_PASSWORD"));
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String database() {
        return database;
    }

    public String user() {
        return user;
    }

    public String password() {
        return password;
    }

    @Override
    public String toString() {
        return "DevOnlyRawPayloadProbeSettings[host=" + host + ", port=" + port
                + ", database=" + database + ", user=" + user + "]";
    }

    private static String required(Map<String, String> environment, String name) {
        String found = environment.get(name);
        if (found == null || found.isBlank()) {
            throw new IllegalArgumentException("缺少环境变量: " + name);
        }
        return found;
    }

    private static String value(Map<String, String> environment, String name, String fallback) {
        String found = environment.get(name);
        if (found == null || found.isBlank()) {
            return fallback;
        }
        return found;
    }

    private static int integer(Map<String, String> environment, String name) {
        String found = required(environment, name);
        try {
            return Integer.parseInt(found);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("环境变量不是整数: " + name);
        }
    }
}
