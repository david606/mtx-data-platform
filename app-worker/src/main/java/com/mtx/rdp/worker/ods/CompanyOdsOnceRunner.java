package com.mtx.rdp.worker.ods;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;
import com.mtx.rdp.messaging.kafka.NonCommittingKafkaPoller;
import com.mtx.rdp.writer.ods.OdsIngestionResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Company ODS 单次验收入口。只有 MTX_RDP_ODS_ONCE=once 时才发送并拉取，然后退出。
 * 平时启动到这里直接返回，不改变 Worker 常驻进程。
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class CompanyOdsOnceRunner implements ApplicationRunner {

    private static final int POLL_ATTEMPTS = 3;

    private final Environment environment;

    private final org.springframework.beans.factory.ObjectProvider<OdsKafkaIngestion> ingestions;

    private final org.springframework.beans.factory.ObjectProvider<OdsIngestionProperties> propertiesProvider;

    public CompanyOdsOnceRunner(Environment environment, org.springframework.beans.factory.ObjectProvider<OdsKafkaIngestion> ingestions, org.springframework.beans.factory.ObjectProvider<OdsIngestionProperties> propertiesProvider) {

        this.environment = environment;
        this.ingestions = ingestions;
        this.propertiesProvider = propertiesProvider;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (!"once".equals(System.getenv("MTX_RDP_ODS_ONCE"))) {
            return;
        }
        int code = 1;
        try {
            code = acceptOnce();
        } catch (RuntimeException exception) {
            evidence("failed detail=" + safe(exception));
        }
        System.exit(code);
    }

    private int acceptOnce() throws Exception {
        if (!List.of(environment.getActiveProfiles()).contains("company")) {
            evidence("profile-missing expected=company");
            return 1;
        }

        OdsKafkaIngestion ingestion = ingestions.getIfAvailable();
        OdsIngestionProperties properties = propertiesProvider.getIfAvailable();

        if (ingestion == null || properties == null) {
            evidence("ods-disabled");
            return 1;
        }

        properties.requireReady();
        evidence("accounts mysql=" + properties.getMysqlUser() + " doris=" + properties.getDorisUsername());
        String topic = properties.getTopic();
        String group = properties.getGroupId();
        String bootstrap = properties.getBootstrapServers();
        String messageId = "ods-acceptance-" + Long.toUnsignedString(System.nanoTime(), 16);
        String marker = "ODS_COMPANY_ACCEPTANCE_" + messageId;
        Instant receivedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);

        try (AdminClient admin = AdminClient.create(adminProperties(bootstrap))) {
            ensureTopic(admin, topic);
            byte[] original = envelope("ods-acceptance", messageId, "ods-acceptance-event", "store-ods-acceptance", marker, receivedAt);

            RecordMetadata first = send(bootstrap, topic, original);

            evidence("produced phase=initial topic=" + first.topic() + " partition=" + first.partition() + " offset=" + first.offset() + " sourceMessageId=" + messageId + " marker=" + marker);

            PollOutcome indexed = pollUntilPresent(ingestion, marker);
            evidence("poll phase=initial " + indexed.summary());
            RecordMetadata conflict = send(bootstrap, topic, envelope("ods-acceptance", messageId, "ods-acceptance-event", "store-ods-conflict", marker, receivedAt));
            evidence("produced phase=conflict topic=" + conflict.topic() + " partition=" + conflict.partition() + " offset=" + conflict.offset());
            PollOutcome drifted = pollUntilPresent(ingestion, marker);
            evidence("poll phase=conflict " + drifted.summary());
            ingestion.close();
            PollOutcome replay = replay(properties, ingestion, marker);
            evidence("poll phase=redelivery " + replay.summary());
            long committed = committedOffsets(admin, group, topic);
            evidence("offset-committed group=" + group + " topic=" + topic + " count=" + committed);

            boolean conflictHeld = drifted.results.size() == 1 && drifted.results.get(0).kind() == OdsIngestionResult.Kind.CONFLICT && !drifted.results.get(0).dorisCalled() && indexed.firstIngestionId().equals(drifted.stored == null ? "" : drifted.stored.ingestionId());

            if (indexed.accepted() && conflictHeld && replay.idempotent(indexed.firstIngestionId()) && committed == 0) {
                return 0;
            }

            return 1;
        }
    }

    private static PollOutcome pollUntilPresent(OdsKafkaIngestion ingestion, String marker) {
        PollOutcome last = new PollOutcome(List.of(), null, false);
        for (int attempt = 1; attempt <= POLL_ATTEMPTS; attempt++) {
            last = read(ingestion, marker, ingestion.pollOnce());
            evidence("poll-attempt n=" + attempt + " " + last.summary());
            if (!last.results.isEmpty()) {
                return last;
            }
        }
        return last;
    }

    private static PollOutcome replay(OdsIngestionProperties properties, OdsKafkaIngestion closed, String marker) {
        Properties client = OdsIngestionConfiguration.consumerProperties(properties);
        Consumer<byte[], byte[]> consumer = new KafkaConsumer<>(client);
        try (OdsKafkaIngestion replay = new OdsKafkaIngestion(new NonCommittingKafkaPoller(consumer, properties.getTopic()), closed.ingestion(), properties.getPollTimeout())) {
            List<OdsIngestionResult> combined = new ArrayList<>();
            for (int attempt = 1; attempt <= POLL_ATTEMPTS && combined.size() < 2; attempt++) {
                combined.addAll(replay.pollOnce());
            }
            return read(closed, marker, combined);
        }
    }

    private static PollOutcome read(OdsKafkaIngestion ingestion, String marker, List<OdsIngestionResult> results) {
        String ingestionId = results.isEmpty() ? "" : results.get(0).ingestionId();
        OdsStoredRaw stored = stored(ingestion, ingestionId);
        boolean markerPresent = stored != null && new String(stored.payload(), StandardCharsets.UTF_8).contains(marker);
        return new PollOutcome(List.copyOf(results), stored, markerPresent);
    }

    private static OdsStoredRaw stored(OdsKafkaIngestion ingestion, String ingestionId) {
        if (ingestionId == null || ingestionId.isBlank()) {
            return null;
        }
        OdsRawReadResult read = ingestion.ingestion().association(ingestionId);
        if (read instanceof OdsRawReadResult.Found found) {
            return found.stored();
        }
        return null;
    }

    private static void ensureTopic(AdminClient admin, String topic) throws Exception {
        try {
            TopicDescription description = admin.describeTopics(List.of(topic)).topicNameValues().get(topic).get(20, TimeUnit.SECONDS);
            int replicas = description.partitions().isEmpty() ? 0 : description.partitions().get(0).replicas().size();
            evidence("topic-exists name=" + topic + " partitions=" + description.partitions().size() + " replicas=" + replicas);
        } catch (ExecutionException exception) {
            if (!(exception.getCause() instanceof UnknownTopicOrPartitionException)) {
                throw exception;
            }
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(20, TimeUnit.SECONDS);
            evidence("topic-created name=" + topic + " partitions=1 replicas=1");
        }
    }

    private static RecordMetadata send(String bootstrap, String topic, byte[] value) throws Exception {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(properties)) {
            return producer.send(new ProducerRecord<>(topic, value)).get(20, TimeUnit.SECONDS);
        }
    }

    private static long committedOffsets(AdminClient admin, String group, String topic) throws Exception {
        try {
            return admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get(20, TimeUnit.SECONDS).keySet().stream().filter(partition -> topic.equals(partition.topic())).count();
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof GroupIdNotFoundException) {
                return 0;
            }
            evidence("offset-query detail=" + cause.getClass().getSimpleName());
            return -1;
        }
    }

    private static byte[] envelope(String sourceSystem, String messageId, String eventId, String storeId, String marker, Instant receivedAt) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("sourceSystem", sourceSystem);
        node.put("sourceMessageId", messageId);
        node.put("sourceEventId", eventId);
        node.put("storeId", storeId);
        node.put("messageType", "ods.acceptance");
        node.put("receivedAt", receivedAt.toString());
        node.put("payloadFormat", "utf-8");
        node.put("payloadText", marker);
        return node.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Properties adminProperties(String bootstrap) {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        properties.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, "20000");
        return properties;
    }

    private static String safe(Throwable exception) {
        String detail = exception.getMessage();
        if (detail == null || detail.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return detail.replace('\n', ' ');
    }

    private static void evidence(String text) {
        System.out.println("ODS_ACCEPTANCE " + text);
    }

    private record PollOutcome(List<OdsIngestionResult> results, OdsStoredRaw stored, boolean markerPresent) {

        private String firstIngestionId() {
            return results.isEmpty() ? "" : results.get(0).ingestionId();
        }

        private boolean accepted() {
            return results.size() == 1 && results.get(0).kind() == OdsIngestionResult.Kind.INDEXED && results.get(0).dorisCalled() && stored != null && stored.status() == OdsIngestionStatus.INDEXED && markerPresent && "store-ods-acceptance".equals(stored.storeId());
        }

        private boolean idempotent(String ingestionId) {
            if (results.size() != 2 || stored == null || !ingestionId.equals(stored.ingestionId())) {
                return false;
            }
            OdsIngestionResult first = results.get(0);
            OdsIngestionResult second = results.get(1);
            return first.kind() == OdsIngestionResult.Kind.ALREADY_INDEXED && !first.dorisCalled() && second.kind() == OdsIngestionResult.Kind.CONFLICT && !second.dorisCalled() && "store-ods-acceptance".equals(stored.storeId()) && markerPresent;
        }

        private String summary() {
            StringBuilder text = new StringBuilder();
            text.append("count=").append(results.size());
            for (OdsIngestionResult result : results) {
                text.append(" kind=").append(result.kind()).append(" ingestionId=").append(result.ingestionId()).append(" dorisCalled=").append(result.dorisCalled()).append(" detail=").append(result.detail().replace('\n', ' '));
            }
            if (stored != null) {
                text.append(" status=").append(stored.status()).append(" storeId=").append(stored.storeId()).append(" length=").append(stored.payloadByteLength()).append(" sha256=").append(stored.payloadSha256()).append(" format=").append(stored.payloadFormat()).append(" markerPresent=").append(markerPresent);
            }
            return text.toString();
        }
    }
}
