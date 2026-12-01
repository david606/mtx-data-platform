package com.mtx.rdp.writer.doris;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Doris Stream Load 的连接参数。
 * <pre>
 * 1. 地址、账号和密码由调用方传入，本类不提供公司环境或生产环境的默认值。
 * 2. 不接受业务库、DEV_ONLY 库和 Doris 内部库，避免这条链路写到现有数据。
 * 3. 文本表示不包含密码。
 * </pre>
 */
public final class DorisWriterSettings {

    static final int MAX_BATCH_ROWS = 10_000;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.-]{0,253}");

    private static final Duration MAX_TIMEOUT = Duration.ofMinutes(10);

    private static final Set<String> DENIED_DATABASES = Set.of(
        "trade_warehouse",
        "trade_flow",
        "mysql",
        "information_schema",
        "mtx_rdp_dev_only");

    private final String feHost;

    private final int feHttpPort;

    private final String database;

    private final String table;

    private final String username;

    private final String password;

    private final List<DorisBackend> backends;

    private final Duration requestTimeout;

    private final int maxBatchRows;

    public DorisWriterSettings(
        String feHost,
        int feHttpPort,
        String database,
        String table,
        String username,
        String password,
        List<DorisBackend> backends,
        Duration requestTimeout,
        int maxBatchRows) {

        if (feHost == null || !HOST.matcher(feHost).matches()) {
            throw new IllegalArgumentException("Doris FE 主机无效");
        }
        if (feHttpPort <= 0 || feHttpPort > 65535) {
            throw new IllegalArgumentException("Doris FE 端口无效");
        }
        if (!IDENTIFIER.matcher(database == null ? "" : database).matches()
            || DENIED_DATABASES.contains(database.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Doris 目标库不被允许");
        }
        if (!IDENTIFIER.matcher(table == null ? "" : table).matches()) {
            throw new IllegalArgumentException("Doris 目标表无效");
        }
        if (username == null || username.isBlank() || "root".equalsIgnoreCase(username)) {
            throw new IllegalArgumentException("Doris 应用账号不能为空，也不能使用 root");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("Doris 密码不能为空");
        }
        if (backends == null || backends.isEmpty()) {
            throw new IllegalArgumentException("Doris BE 允许列表不能为空");
        }
        if (requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()
            || requestTimeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("Doris 请求超时必须大于 0 且不超过 10 分钟");
        }
        if (maxBatchRows <= 0 || maxBatchRows > MAX_BATCH_ROWS) {
            throw new IllegalArgumentException("Doris 批量上限无效");
        }

        this.feHost = feHost;
        this.feHttpPort = feHttpPort;
        this.database = database;
        this.table = table;
        this.username = username;
        this.password = password;
        this.backends = List.copyOf(backends);
        this.requestTimeout = requestTimeout;
        this.maxBatchRows = maxBatchRows;
    }

    public static List<DorisBackend> parseBackends(String allowlist) {
        if (allowlist == null || allowlist.isBlank()) {
            throw new IllegalArgumentException("Doris BE 允许列表不能为空");
        }

        List<DorisBackend> backends = new ArrayList<>();

        for (String item : allowlist.split(",")) {
            String trimmed = item.trim();
            int colon = trimmed.lastIndexOf(':');
            if (colon <= 0 || colon == trimmed.length() - 1) {
                throw new IllegalArgumentException("Doris BE 允许列表无效");
            }
            int port;
            try {
                port = Integer.parseInt(trimmed.substring(colon + 1));
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Doris BE 允许列表无效");
            }
            backends.add(new DorisBackend(trimmed.substring(0, colon), port));
        }

        return List.copyOf(backends);
    }

    public String feHost() {
        return feHost;
    }

    public int feHttpPort() {
        return feHttpPort;
    }

    public String database() {
        return database;
    }

    public String table() {
        return table;
    }

    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    public List<DorisBackend> backends() {
        return backends;
    }

    public Duration requestTimeout() {
        return requestTimeout;
    }

    public int maxBatchRows() {
        return maxBatchRows;
    }

    @Override
    public String toString() {
        return "DorisWriterSettings[feHost=" + feHost + ", feHttpPort=" + feHttpPort
            + ", database=" + database + ", table=" + table + "]";
    }
}
