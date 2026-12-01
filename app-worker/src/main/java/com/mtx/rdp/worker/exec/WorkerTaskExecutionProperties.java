package com.mtx.rdp.worker.exec;

import com.mtx.rdp.worker.devonly.DevOnlyRawPayloadProbeSettings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 常规 Worker 的 DEV_ONLY 任务执行参数。
 * <pre>
 * 1. 默认关闭。关闭时不读取口令，也不打开连接。
 * 2. 手动验收的 MTX_RDP_DEV_EXEC_ACCEPTANCE 不绑定到这里。
 * 3. 文本不包含口令。
 * </pre>
 */
@ConfigurationProperties(prefix = "mtx.rdp.exec")
public class WorkerTaskExecutionProperties {

    private boolean enabled;

    private String placement = "LOCAL";

    private String scope = "DEV_ONLY";

    private String host = "";

    private int port = DevOnlyExecLaunchGuard.LOCAL_PORT;

    private String database = DevOnlyExecLaunchGuard.DATABASE;

    private String user = "";

    private String password = "";

    private String payloadTable = DevOnlyRawPayloadProbeSettings.TABLE;

    private Duration idleInterval;

    private Duration connectionTimeout = Duration.ofSeconds(5);

    private Duration statementTimeout = Duration.ofSeconds(30);

    private Duration socketTimeout = Duration.ofSeconds(30);

    public void requireReady() {
        if (!enabled) {
            throw new IllegalStateException("任务执行未开启");
        }
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyExecLaunchGuard.decide(
                true, placement, scope, host, port, database);
        if (!decision.allowed()) {
            throw new IllegalStateException(decision.reason());
        }
        if (user == null || user.isBlank() || "root".equalsIgnoreCase(user)) {
            throw new IllegalStateException("MySQL 应用账号不能为空，也不能使用 root");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("MySQL 密码不能为空");
        }
        if (payloadTable == null || payloadTable.isBlank()) {
            throw new IllegalStateException("原文表名不能为空");
        }
        if (idleInterval == null || idleInterval.isZero() || idleInterval.isNegative()) {
            throw new IllegalStateException("空闲等待必须大于 0");
        }
        requireMillis(connectionTimeout, "连接建立超时");
        statementTimeoutSeconds();
        requireMillis(socketTimeout, "Socket 超时");
    }

    /**
     * Connector/J {@code setQueryTimeout} 只接受整数秒。不足 1 秒会被驱动当成不设超时。
     */
    public int statementTimeoutSeconds() {
        requireMillis(statementTimeout, "语句超时");
        long seconds = statementTimeout.getSeconds();
        if (statementTimeout.getNano() != 0 || seconds < 1 || seconds > Integer.MAX_VALUE / 1000L) {
            throw new IllegalStateException("语句超时必须是 1 到 2147483 之间的整数秒");
        }
        return (int) seconds;
    }

    private static void requireMillis(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(name + "必须为正数");
        }
        try {
            long millis = value.toMillis();
            if (value.getNano() % 1_000_000 != 0 || millis > Integer.MAX_VALUE) {
                throw new IllegalStateException(name + "必须是不超过 2147483647 毫秒的整数毫秒");
            }
        } catch (ArithmeticException exception) {
            throw new IllegalStateException(name + "必须是不超过 2147483647 毫秒的整数毫秒", exception);
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getPlacement() {
        return placement;
    }

    public void setPlacement(String placement) {
        this.placement = placement;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getDatabase() {
        return database;
    }

    public void setDatabase(String database) {
        this.database = database;
    }

    public String getUser() {
        return user;
    }

    public void setUser(String user) {
        this.user = user;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getPayloadTable() {
        return payloadTable;
    }

    public void setPayloadTable(String payloadTable) {
        this.payloadTable = payloadTable;
    }

    public Duration getIdleInterval() {
        return idleInterval;
    }

    public void setIdleInterval(Duration idleInterval) {
        this.idleInterval = idleInterval;
    }

    public Duration getConnectionTimeout() {
        return connectionTimeout;
    }

    public void setConnectionTimeout(Duration connectionTimeout) {
        this.connectionTimeout = connectionTimeout;
    }

    public Duration getStatementTimeout() {
        return statementTimeout;
    }

    public void setStatementTimeout(Duration statementTimeout) {
        this.statementTimeout = statementTimeout;
    }

    public Duration getSocketTimeout() {
        return socketTimeout;
    }

    public void setSocketTimeout(Duration socketTimeout) {
        this.socketTimeout = socketTimeout;
    }

    @Override
    public String toString() {
        return "WorkerTaskExecutionProperties[enabled=" + enabled
                + ", placement=" + placement
                + ", scope=" + scope
                + ", host=" + host
                + ", port=" + port
                + ", database=" + database
                + ", user=" + user
                + ", payloadTable=" + payloadTable
                + ", idleInterval=" + idleInterval
                + ", connectionTimeout=" + connectionTimeout
                + ", statementTimeout=" + statementTimeout
                + ", socketTimeout=" + socketTimeout
                + "]";
    }
}
