package com.mtx.rdp.worker.ods;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawMessage;
import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsRawRepository;
import com.mtx.rdp.core.ods.OdsRawSaveResult;
import com.mtx.rdp.core.ods.OdsStatusResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;
import com.mtx.rdp.messaging.kafka.NonCommittingKafkaPoller;
import com.mtx.rdp.worker.doris.DorisHttpDouble;
import com.mtx.rdp.writer.doris.DorisOdsIndexWriter;
import com.mtx.rdp.writer.doris.DorisWriteOutcome;
import com.mtx.rdp.writer.doris.DorisWriterSettings;
import com.mtx.rdp.writer.ods.OdsIngestion;
import com.mtx.rdp.writer.ods.OdsIngestionResult;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class OdsKafkaIngestionTest {

    @Test
    void redeliveryWithoutCommitKeepsOneBodyAndOneIndexRequest() throws Exception {
        byte[] payload = "甲\n\"é".getBytes(StandardCharsets.UTF_8);
        byte[] record = envelope(payload);
        AtomicInteger commits = new AtomicInteger();
        AtomicInteger polls = new AtomicInteger();
        MemoryRepository repository = new MemoryRepository();
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200,
                "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}");
                DorisOdsIndexWriter writer = DorisOdsIndexWriter.open(settings(fe.port()))) {
            OdsIngestion ingestion = new OdsIngestion(repository, writer::write);
            try (OdsKafkaIngestion kafka = new OdsKafkaIngestion(
                    new NonCommittingKafkaPoller(consumer(commits, polls, record), "ods.raw"),
                    ingestion, Duration.ofMillis(200))) {
                OdsIngestionResult first = kafka.pollOnce().get(0);
                OdsIngestionResult second = kafka.pollOnce().get(0);
                OdsStoredRaw stored = assertInstanceOf(
                        OdsRawReadResult.Found.class, ingestion.association(first.ingestionId())).stored();

                assertEquals(OdsIngestionResult.Kind.INDEXED, first.kind());
                assertEquals(OdsIngestionResult.Kind.ALREADY_INDEXED, second.kind());
                assertFalse(second.dorisCalled());
                assertEquals(0, commits.get());
                assertEquals(1, fe.requests());
                assertFalse(fe.body().contains("甲"));
                assertEquals(payload.length, stored.payloadByteLength());
                assertEquals(new String(payload, StandardCharsets.UTF_8), new String(stored.payload(), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    void invalidMessageDoesNotPersist() {
        MemoryRepository repository = new MemoryRepository();
        AtomicInteger commits = new AtomicInteger();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            throw new IllegalStateException("不应该发布");
        });
        try (OdsKafkaIngestion kafka = new OdsKafkaIngestion(
                new NonCommittingKafkaPoller(consumer(commits, new AtomicInteger(), "hello".getBytes(StandardCharsets.UTF_8)), "ods.raw"),
                ingestion, Duration.ofMillis(200))) {
            OdsIngestionResult result = kafka.pollOnce().get(0);
            assertEquals(OdsIngestionResult.Kind.REJECTED, result.kind());
            assertEquals(0, commits.get());
            assertEquals(0, repository.rows);
        }
    }

    @Test
    void odsConsumerDoesNotAutoCommitAndStartsAtTheEarliestOffset() {
        OdsIngestionProperties properties = new OdsIngestionProperties();
        properties.setBootstrapServers("192.168.1.51:9092");
        properties.setGroupId("mtx-rdp-ods-company-acceptance");
        properties.setMaxPollRecords(100);
        properties.setRequestTimeout(Duration.ofSeconds(30));

        Properties client = OdsIngestionConfiguration.consumerProperties(properties);

        assertEquals("false", client.getProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG));
        assertEquals("earliest", client.getProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG));
        assertEquals("mtx-rdp-ods-company-acceptance", client.getProperty(ConsumerConfig.GROUP_ID_CONFIG));
    }

    @Test
    void disabledIngestionDoesNotOpenAndIncompleteConfigurationFails() {
        new ApplicationContextRunner()
                .withUserConfiguration(OdsIngestionConfiguration.class)
                .run(context -> assertFalse(context.containsBean("odsKafkaIngestion")));
        new ApplicationContextRunner()
                .withUserConfiguration(OdsIngestionConfiguration.class)
                .withPropertyValues("mtx.rdp.ods.ingestion.enabled=true")
                .run(context -> assertTrue(context.getStartupFailure().getMessage().contains("ODS 摄取配置不完整")));
        new ApplicationContextRunner()
                .withUserConfiguration(OdsIngestionConfiguration.class, StubConnections.class)
                .withPropertyValues(readyProperties())
                .withPropertyValues("mtx.rdp.ods.ingestion.configured-consumer=false")
                .run(context -> {
                    assertFalse(context.containsBean("odsKafkaIngestion"));
                    assertTrue(context.containsBean("odsIngestion"));
                });
    }

    private static String[] readyProperties() {
        return new String[] {
                "mtx.rdp.ods.ingestion.enabled=true",
                "mtx.rdp.ods.ingestion.mysql-host=127.0.0.1",
                "mtx.rdp.ods.ingestion.mysql-port=3306",
                "mtx.rdp.ods.ingestion.mysql-database=mtx_rdp_ods",
                "mtx.rdp.ods.ingestion.mysql-table=ods_raw_message",
                "mtx.rdp.ods.ingestion.mysql-user=mtx_rdp_ods",
                "mtx.rdp.ods.ingestion.mysql-password=secret",
                "mtx.rdp.ods.ingestion.index-table=ods_raw_message_index",
                "mtx.rdp.ods.ingestion.doris-fe-host=127.0.0.1",
                "mtx.rdp.ods.ingestion.doris-fe-http-port=8030",
                "mtx.rdp.ods.ingestion.doris-be-allowlist=127.0.0.1:8040",
                "mtx.rdp.ods.ingestion.doris-database=mtx_rdp",
                "mtx.rdp.ods.ingestion.doris-username=mtx_rdp_ods_index",
                "mtx.rdp.ods.ingestion.doris-password=secret",
                "mtx.rdp.ods.ingestion.bootstrap-servers=127.0.0.1:9092",
                "mtx.rdp.ods.ingestion.topic=mtx.rdp.ods.raw-message.company-dev",
                "mtx.rdp.ods.ingestion.group-id=mtx-rdp-ods-company-acceptance"
        };
    }

    @Configuration
    static class StubConnections {

        @Bean
        OdsIngestionConfiguration.ConnectionOpener odsConnectionOpener() {
            return properties -> (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                        if ("close".equals(method.getName()) || method.getDeclaringClass() == Object.class) {
                            return method.getName().equals("hashCode") ? System.identityHashCode(proxy) : null;
                        }
                        return null;
                    });
        }
    }

    private static DorisWriterSettings settings(int port) {
        return new DorisWriterSettings(
                "127.0.0.1", port, "mtx_rdp", "ods_raw_message_index", "ods_writer", "assembly-secret",
                DorisWriterSettings.parseBackends("127.0.0.1:8040"), Duration.ofSeconds(2), 10);
    }

    private static byte[] envelope(byte[] payload) {
        String text = new String(payload, StandardCharsets.UTF_8)
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n");
        String json = "{\"sourceSystem\":\"pos\",\"sourceMessageId\":\"msg-1\",\"sourceEventId\":\"evt-1\","
                + "\"storeId\":\"store-1\",\"messageType\":\"order.created\","
                + "\"receivedAt\":\"2026-12-01T02:03:04.005Z\",\"payloadFormat\":\"utf-8\",\"payloadText\":\""
                + text + "\"}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static Consumer<byte[], byte[]> consumer(AtomicInteger commits, AtomicInteger polls, byte[] value) {
        return (Consumer<byte[], byte[]>) Proxy.newProxyInstance(
                Consumer.class.getClassLoader(), new Class<?>[] {Consumer.class}, (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return System.identityHashCode(proxy);
                    }
                    return switch (method.getName()) {
                        case "subscribe", "close", "assign", "wakeup" -> null;
                        case "commitSync", "commitAsync" -> {
                            commits.incrementAndGet();
                            yield null;
                        }
                        case "poll" -> {
                            if (polls.getAndIncrement() >= 2) {
                                yield ConsumerRecords.empty();
                            }
                            TopicPartition partition = new TopicPartition("ods.raw", 0);
                            ConsumerRecord<byte[], byte[]> record = new ConsumerRecord<>("ods.raw", 0, polls.get(), new byte[0], value);
                            yield new ConsumerRecords<>(Map.of(partition, List.of(record)));
                        }
                        default -> null;
                    };
                });
    }

    private static final class MemoryRepository implements OdsRawRepository {

        private OdsStoredRaw stored;

        private int rows;

        @Override
        public OdsRawSaveResult insert(OdsRawMessage message) {
            if (stored == null) {
                rows++;
                stored = copy(message, OdsIngestionStatus.BODY_STORED);
                return new OdsRawSaveResult.Inserted(stored);
            }
            return new OdsRawSaveResult.Existing(stored);
        }

        @Override
        public OdsStatusResult updateStatus(String ingestionId, OdsIngestionStatus expected, OdsIngestionStatus next) {
            stored = copyStatus(next);
            return new OdsStatusResult.Updated(next);
        }

        @Override
        public OdsRawReadResult findByIngestionId(String ingestionId) {
            return new OdsRawReadResult.Found(stored);
        }

        private OdsStoredRaw copyStatus(OdsIngestionStatus status) {
            return new OdsStoredRaw(
                    stored.ingestionId(), stored.sourceSystem(), stored.sourceMessageId(), stored.sourceEventId(),
                    stored.storeId(), stored.messageType(), stored.receivedAt(), stored.payloadFormat(),
                    stored.payloadByteLength(), stored.payloadSha256(), stored.payload(), stored.rawPayloadReference(), status);
        }

        private static OdsStoredRaw copy(OdsRawMessage message, OdsIngestionStatus status) {
            byte[] payload = message.payload();
            return new OdsStoredRaw(
                    message.ingestionId(), message.sourceSystem(), message.sourceMessageId(), message.sourceEventId(),
                    message.storeId(), message.messageType(), message.receivedAt(), message.payloadFormat(),
                    payload.length, message.payloadSha256(), payload, message.rawPayloadReference(), status);
        }
    }
}
