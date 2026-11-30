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
                + "]";
    }
}
