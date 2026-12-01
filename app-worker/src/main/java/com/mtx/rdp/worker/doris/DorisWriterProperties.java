package com.mtx.rdp.worker.doris;

import java.time.Duration;
import java.util.List;

import com.mtx.rdp.writer.doris.DorisBackend;
import com.mtx.rdp.writer.doris.DorisWriterSettings;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Doris Writer 的独立连接配置。默认关闭，不复用 DEV_ONLY 的 Doris 探测配置。
 */
@ConfigurationProperties(prefix = "mtx.rdp.doris.writer")
public class DorisWriterProperties {

    private boolean enabled;

    private String feHost = "";

    private int feHttpPort;

    private String beAllowlist = "";

    private String database = "";

    private String table = "";

    private String username = "";

    private String password = "";

    private Duration requestTimeout = Duration.ofSeconds(30);

    private int maxBatchRows = 500;

    public DorisWriterSettings toSettings() {
        requireReady();
        List<DorisBackend> backends = DorisWriterSettings.parseBackends(beAllowlist);
        return new DorisWriterSettings(
                feHost, feHttpPort, database, table, username, password, backends, requestTimeout, maxBatchRows);
    }

    public void requireReady() {
        if (!enabled) {
            throw new IllegalStateException("Doris Writer 未开启");
        }
        if (feHost.isBlank() || database.isBlank() || table.isBlank() || username.isBlank() || password.isBlank()
                || beAllowlist.isBlank()) {
            throw new IllegalStateException("Doris Writer 配置不完整");
        }
        if (feHttpPort <= 0) {
            throw new IllegalStateException("Doris FE 端口无效");
        }
        if (requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalStateException("Doris 请求超时必须大于 0");
        }
        if (maxBatchRows <= 0) {
            throw new IllegalStateException("Doris 批量上限无效");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getFeHost() {
        return feHost;
    }

    public void setFeHost(String feHost) {
        this.feHost = feHost;
    }

    public int getFeHttpPort() {
        return feHttpPort;
    }

    public void setFeHttpPort(int feHttpPort) {
        this.feHttpPort = feHttpPort;
    }

    public String getBeAllowlist() {
        return beAllowlist;
    }

    public void setBeAllowlist(String beAllowlist) {
        this.beAllowlist = beAllowlist;
    }

    public String getDatabase() {
        return database;
    }

    public void setDatabase(String database) {
        this.database = database;
    }

    public String getTable() {
        return table;
    }

    public void setTable(String table) {
        this.table = table;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public int getMaxBatchRows() {
        return maxBatchRows;
    }

    public void setMaxBatchRows(int maxBatchRows) {
        this.maxBatchRows = maxBatchRows;
    }
}
