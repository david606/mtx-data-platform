package com.mtx.rdp.messaging.kafka;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;

/**
 * 不提交 Offset 的 Kafka 拉取。
 * <pre>
 * 1. 只订阅配置中的 Topic，并复制 Value 字节。
 * 2. 不调用 commitSync 或 commitAsync。
 * 3. 不从 Key、Header 推导业务事件身份。
 * </pre>
 */
public final class NonCommittingKafkaPoller implements ByteMessagePoller {

    private final Consumer<byte[], byte[]> consumer;

    private final AtomicBoolean closed = new AtomicBoolean();

    public NonCommittingKafkaPoller(Consumer<byte[], byte[]> consumer, String topic) {
        if (consumer == null) {
            throw new IllegalArgumentException("Kafka Consumer 不能为空");
        }
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("Kafka Topic 不能为空");
        }
        this.consumer = consumer;
        consumer.subscribe(List.of(topic));
    }

    @Override
    public List<PolledValue> poll(Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("拉取时限必须大于 0");
        }
        ConsumerRecords<byte[], byte[]> records = consumer.poll(timeout);
        List<PolledValue> values = new ArrayList<>();
        for (ConsumerRecord<byte[], byte[]> record : records) {
            values.add(new PolledValue(record.value()));
        }
        return List.copyOf(values);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        consumer.close();
    }
}
