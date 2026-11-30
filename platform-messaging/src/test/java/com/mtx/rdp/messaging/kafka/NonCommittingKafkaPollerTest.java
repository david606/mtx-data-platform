package com.mtx.rdp.messaging.kafka;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

class NonCommittingKafkaPollerTest {

    @Test
    void copiesValueBytesAndDoesNotCommit() {
        byte[] original = new byte[] {1, 2, 3};
        AtomicInteger commits = new AtomicInteger();
        Consumer<byte[], byte[]> consumer = consumer(original, commits);
        List<PolledValue> values;
        try (NonCommittingKafkaPoller poller = new NonCommittingKafkaPoller(consumer, "mtx.raw")) {
            values = poller.poll(Duration.ofMillis(200));
        }
        original[0] = 9;
        assertEquals(1, values.size());
        assertArrayEquals(new byte[] {1, 2, 3}, values.get(0).value());
        assertEquals(0, commits.get());
    }

    @Test
    void keepsNullValueWithoutDerivingIdentity() {
        AtomicInteger commits = new AtomicInteger();
        try (NonCommittingKafkaPoller poller = new NonCommittingKafkaPoller(consumer(null, commits), "mtx.raw")) {
            List<PolledValue> values = poller.poll(Duration.ofMillis(200));
            assertEquals(1, values.size());
            assertNull(values.get(0).value());
        }
        assertEquals(0, commits.get());
    }

    @Test
    void consumerPropertiesDisableAutoCommit() {
        var properties = KafkaConsumerConfigurations.byteConsumer("127.0.0.1:9092", "mtx-rdp", 10, 1000);
        assertEquals("false", properties.getProperty("enable.auto.commit"));
        assertEquals("org.apache.kafka.common.serialization.ByteArrayDeserializer",
                properties.getProperty("value.deserializer"));
    }

    @SuppressWarnings("unchecked")
    private static Consumer<byte[], byte[]> consumer(byte[] value, AtomicInteger commits) {
        ConsumerRecord<byte[], byte[]> record = new ConsumerRecord<>("mtx.raw", 0, 4L, new byte[] {9}, value);
        ConsumerRecords<byte[], byte[]> records = new ConsumerRecords<>(
                Map.of(new TopicPartition("mtx.raw", 0), List.of(record)));
        return (Consumer<byte[], byte[]>) Proxy.newProxyInstance(
                Consumer.class.getClassLoader(),
                new Class<?>[] {Consumer.class},
                (proxy, method, args) -> {
                    if (method.getName().startsWith("commit")) {
                        commits.incrementAndGet();
                        return null;
                    }
                    if ("poll".equals(method.getName())) {
                        return records;
                    }
                    if ("subscribe".equals(method.getName()) || "close".equals(method.getName())) {
                        return null;
                    }
                    if (method.getReturnType().equals(boolean.class)) {
                        return false;
                    }
                    if (method.getReturnType().equals(int.class)) {
                        return 0;
                    }
                    if (method.getReturnType().equals(long.class)) {
                        return 0L;
                    }
                    return null;
                });
    }
}
