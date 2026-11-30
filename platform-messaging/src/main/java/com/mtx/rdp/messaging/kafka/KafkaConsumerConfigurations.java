package com.mtx.rdp.messaging.kafka;

import java.util.Properties;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;

/**
 * 正式消费的 Kafka 客户端参数。
 * <pre>
 * 1. 自动提交保持关闭。
 * 2. Value 使用字节反序列化，不把原文转成字符串。
 * 3. 地址、组和拉取条数由调用方传入，不写环境地址。
 * </pre>
 */
public final class KafkaConsumerConfigurations {

    private KafkaConsumerConfigurations() {
    }

    public static Properties byteConsumer(
            String bootstrapServers,
            String groupId,
            int maxPollRecords,
            int requestTimeoutMillis) {
        if (bootstrapServers == null || bootstrapServers.isBlank()) {
            throw new IllegalArgumentException("Kafka 地址不能为空");
        }
        if (groupId == null || groupId.isBlank()) {
            throw new IllegalArgumentException("Kafka 消费组不能为空");
        }
        if (maxPollRecords <= 0) {
            throw new IllegalArgumentException("单次拉取条数必须大于 0");
        }
        if (requestTimeoutMillis <= 0) {
            throw new IllegalArgumentException("Kafka 请求超时必须大于 0");
        }
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, Integer.toString(maxPollRecords));
        properties.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, Integer.toString(requestTimeoutMillis));
        return properties;
    }
}
