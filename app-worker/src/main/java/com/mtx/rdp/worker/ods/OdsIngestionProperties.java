package com.mtx.rdp.worker.ods;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ODS 第一条链路的开关和连接参数。默认关闭，不提供环境地址。
 */
@ConfigurationProperties(prefix = "mtx.rdp.ods.ingestion")
public class OdsIngestionProperties {

    private boolean enabled;

    private String mysqlHost = "";

    private int mysqlPort;

    private String mysqlDatabase = "";

    private String mysqlTable = "ods_raw_message";

    private String mysqlUser = "";

    private String mysqlPassword = "";

    private Duration mysqlConnectTimeout = Duration.ofSeconds(5);

    private Duration mysqlStatementTimeout = Duration.ofSeconds(30);

    private Duration mysqlSocketTimeout = Duration.ofSeconds(30);

    private String indexTable = "";

    private String dorisFeHost = "";

    private int dorisFeHttpPort;

    private int dorisFeQueryPort = 9030;

    private String dorisBeAllowlist = "";

    private String dorisDatabase = "";

    private String dorisUsername = "";

    private String dorisPassword = "";

    private Duration dorisRequestTimeout = Duration.ofSeconds(30);

    private int dorisMaxBatchRows = 500;

    private String bootstrapServers = "";

    private String topic = "";

    private String groupId = "";

    private Duration pollTimeout = Duration.ofSeconds(1);

    private Duration requestTimeout = Duration.ofSeconds(30);

    private int maxPollRecords = 100;

    public void requireReady() {
        if (!enabled) {
            throw new IllegalStateException("ODS 摄取未开启");
        }
        if (mysqlHost.isBlank() || mysqlDatabase.isBlank() || mysqlTable.isBlank()
                || mysqlUser.isBlank() || mysqlPassword.isBlank() || indexTable.isBlank()
                || dorisFeHost.isBlank() || dorisBeAllowlist.isBlank() || dorisDatabase.isBlank()
                || dorisUsername.isBlank() || dorisPassword.isBlank()
                || bootstrapServers.isBlank() || topic.isBlank() || groupId.isBlank()) {
            throw new IllegalStateException("ODS 摄取配置不完整");
        }
        if ("root".equalsIgnoreCase(mysqlUser) || "root".equalsIgnoreCase(dorisUsername)) {
            throw new IllegalStateException("ODS 账号不能使用 root");
        }
        if (mysqlPort <= 0 || mysqlPort > 65535 || dorisFeHttpPort <= 0 || dorisFeHttpPort > 65535
                || dorisFeQueryPort <= 0 || dorisFeQueryPort > 65535) {
            throw new IllegalStateException("ODS 端口无效");
        }
        if (!positive(mysqlConnectTimeout) || !positive(mysqlStatementTimeout) || !positive(mysqlSocketTimeout)
                || !positive(dorisRequestTimeout) || !positive(pollTimeout) || !positive(requestTimeout)
                || maxPollRecords <= 0 || dorisMaxBatchRows <= 0) {
            throw new IllegalStateException("ODS 超时或拉取条数无效");
        }
    }

    private static boolean positive(Duration value) {
        return value != null && !value.isZero() && !value.isNegative();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getMysqlHost() {
        return mysqlHost;
    }

    public void setMysqlHost(String mysqlHost) {
        this.mysqlHost = mysqlHost;
    }

    public int getMysqlPort() {
        return mysqlPort;
    }

    public void setMysqlPort(int mysqlPort) {
        this.mysqlPort = mysqlPort;
    }

    public String getMysqlDatabase() {
        return mysqlDatabase;
    }

    public void setMysqlDatabase(String mysqlDatabase) {
        this.mysqlDatabase = mysqlDatabase;
    }

    public String getMysqlTable() {
        return mysqlTable;
    }

    public void setMysqlTable(String mysqlTable) {
        this.mysqlTable = mysqlTable;
    }

    public String getMysqlUser() {
        return mysqlUser;
    }

    public void setMysqlUser(String mysqlUser) {
        this.mysqlUser = mysqlUser;
    }

    public String getMysqlPassword() {
        return mysqlPassword;
    }

    public void setMysqlPassword(String mysqlPassword) {
        this.mysqlPassword = mysqlPassword;
    }

    public Duration getMysqlConnectTimeout() {
        return mysqlConnectTimeout;
    }

    public void setMysqlConnectTimeout(Duration mysqlConnectTimeout) {
        this.mysqlConnectTimeout = mysqlConnectTimeout;
    }

    public Duration getMysqlStatementTimeout() {
        return mysqlStatementTimeout;
    }

    public void setMysqlStatementTimeout(Duration mysqlStatementTimeout) {
        this.mysqlStatementTimeout = mysqlStatementTimeout;
    }

    public Duration getMysqlSocketTimeout() {
        return mysqlSocketTimeout;
    }

    public void setMysqlSocketTimeout(Duration mysqlSocketTimeout) {
        this.mysqlSocketTimeout = mysqlSocketTimeout;
    }

    public String getIndexTable() {
        return indexTable;
    }

    public void setIndexTable(String indexTable) {
        this.indexTable = indexTable;
    }

    public String getDorisFeHost() {
        return dorisFeHost;
    }

    public void setDorisFeHost(String dorisFeHost) {
        this.dorisFeHost = dorisFeHost;
    }

    public int getDorisFeHttpPort() {
        return dorisFeHttpPort;
    }

    public void setDorisFeHttpPort(int dorisFeHttpPort) {
        this.dorisFeHttpPort = dorisFeHttpPort;
    }

    public int getDorisFeQueryPort() {
        return dorisFeQueryPort;
    }

    public void setDorisFeQueryPort(int dorisFeQueryPort) {
        this.dorisFeQueryPort = dorisFeQueryPort;
    }

    public String getDorisBeAllowlist() {
        return dorisBeAllowlist;
    }

    public void setDorisBeAllowlist(String dorisBeAllowlist) {
        this.dorisBeAllowlist = dorisBeAllowlist;
    }

    public String getDorisDatabase() {
        return dorisDatabase;
    }

    public void setDorisDatabase(String dorisDatabase) {
        this.dorisDatabase = dorisDatabase;
    }

    public String getDorisUsername() {
        return dorisUsername;
    }

    public void setDorisUsername(String dorisUsername) {
        this.dorisUsername = dorisUsername;
    }

    public String getDorisPassword() {
        return dorisPassword;
    }

    public void setDorisPassword(String dorisPassword) {
        this.dorisPassword = dorisPassword;
    }

    public Duration getDorisRequestTimeout() {
        return dorisRequestTimeout;
    }

    public void setDorisRequestTimeout(Duration dorisRequestTimeout) {
        this.dorisRequestTimeout = dorisRequestTimeout;
    }

    public int getDorisMaxBatchRows() {
        return dorisMaxBatchRows;
    }

    public void setDorisMaxBatchRows(int dorisMaxBatchRows) {
        this.dorisMaxBatchRows = dorisMaxBatchRows;
    }

    public String getBootstrapServers() {
        return bootstrapServers;
    }

    public void setBootstrapServers(String bootstrapServers) {
        this.bootstrapServers = bootstrapServers;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getGroupId() {
        return groupId;
    }

    public void setGroupId(String groupId) {
        this.groupId = groupId;
    }

    public Duration getPollTimeout() {
        return pollTimeout;
    }

    public void setPollTimeout(Duration pollTimeout) {
        this.pollTimeout = pollTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public int getMaxPollRecords() {
        return maxPollRecords;
    }

    public void setMaxPollRecords(int maxPollRecords) {
        this.maxPollRecords = maxPollRecords;
    }
}
