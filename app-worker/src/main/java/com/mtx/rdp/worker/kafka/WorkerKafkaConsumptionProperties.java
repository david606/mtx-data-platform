package com.mtx.rdp.worker.kafka;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 正式 Kafka 消费参数。
 * 默认关闭。开启后地址、Topic、消费组和来源名称必须来自配置。
 */
@ConfigurationProperties(prefix = "mtx.rdp.kafka.consumer")
public class WorkerKafkaConsumptionProperties {

    private boolean enabled;

    private String bootstrapServers = "";

    private String topic = "";

    private String groupId = "";

    private String sourceName = "";

    private Duration pollTimeout = Duration.ofSeconds(1);

    private Duration requestTimeout = Duration.ofSeconds(30);

    private int maxPollRecords = 100;

    private String clientId = "mtx-rdp-worker";

    public void requireReady() {
        if (!enabled) {
            throw new IllegalStateException("Kafka 消费未开启");
        }
        if (bootstrapServers.isBlank() || topic.isBlank() || groupId.isBlank() || sourceName.isBlank()
                || clientId.isBlank()) {
            throw new IllegalStateException("Kafka 消费配置不完整");
        }
        if (pollTimeout == null || pollTimeout.isNegative() || pollTimeout.isZero()) {
            throw new IllegalStateException("Kafka 拉取时限必须大于 0");
        }
        if (requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalStateException("Kafka 请求超时必须大于 0");
        }
        if (maxPollRecords <= 0) {
            throw new IllegalStateException("Kafka 单次拉取条数必须大于 0");
        }
        if (requestTimeout.toMillis() > Integer.MAX_VALUE) {
            throw new IllegalStateException("Kafka 请求超时超出客户端范围");
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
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

    public String getSourceName() {
        return sourceName;
    }

    public void setSourceName(String sourceName) {
        this.sourceName = sourceName;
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

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }
}
