package com.mtx.rdp.worker.ods;

import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;
import com.mtx.rdp.messaging.kafka.NonCommittingKafkaPoller;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.DorisState;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.IndexView;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.MysqlView;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.Observation;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.ResultView;
import com.mtx.rdp.worker.ods.CompanyOdsIndexProbe.Read;
import com.mtx.rdp.writer.ods.OdsIngestion;
import com.mtx.rdp.writer.ods.OdsIngestionResult;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Company ODS 单次验收入口。只有 MTX_RDP_ODS_ONCE=once 时才发送并拉取，然后退出。
 * 每次使用带 runId 的新 Topic，不读取配置里的固定 Topic，也不提交 Offset。
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class CompanyOdsOnceRunner implements ApplicationRunner {

    private static final int POLL_ATTEMPTS = 3;

    private static final int TOPIC_PARTITIONS = 1;

    private static final short TOPIC_REPLICAS = 1;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_]+");

    private final Environment environment;

    private final ObjectProvider<OdsKafkaIngestion> ingestions;

    private final ObjectProvider<OdsIngestionProperties> propertiesProvider;

    private final ObjectProvider<OdsIngestionConfiguration.OdsMysqlSession> sessions;

    public CompanyOdsOnceRunner(
            Environment environment,
            ObjectProvider<OdsKafkaIngestion> ingestions,
            ObjectProvider<OdsIngestionProperties> propertiesProvider,
            ObjectProvider<OdsIngestionConfiguration.OdsMysqlSession> sessions) {
        this.environment = environment;
        this.ingestions = ingestions;
        this.propertiesProvider = propertiesProvider;
        this.sessions = sessions;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!"once".equals(System.getenv("MTX_RDP_ODS_ONCE"))) {
            return;
        }
        int code = 1;
        try {
            code = acceptOnce();
        } catch (Exception exception) {
            evidence("failed detail=" + safe(exception));
        }
        System.exit(code);
    }

    private int acceptOnce() throws Exception {
        if (!List.of(environment.getActiveProfiles()).contains("company")) {
            evidence("profile-missing expected=company");
            return 1;
        }
        OdsKafkaIngestion configured = ingestions.getIfAvailable();
        OdsIngestionProperties properties = propertiesProvider.getIfAvailable();
        OdsIngestionConfiguration.OdsMysqlSession session = sessions.getIfAvailable();
        if (configured == null || properties == null || session == null) {
            evidence("ods-disabled");
            return 1;
        }
        properties.requireReady();
        String runId = CompanyOdsAcceptance.newRunId();
        String topic = CompanyOdsAcceptance.topic(runId);
        String group = properties.getGroupId();
        String messageId = CompanyOdsAcceptance.messageId(runId);
        String expectedId = CompanyOdsAcceptance.ingestionId(runId);
        evidence("run runId=" + runId + " topic=" + topic + " group=" + group
                + " mysql=" + properties.getMysqlUser() + " doris=" + properties.getDorisUsername());
        Instant receivedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        try (AdminClient admin = AdminClient.create(adminProperties(properties.getBootstrapServers()))) {
            createTopic(admin, topic);
            RecordMetadata first = send(properties.getBootstrapServers(), topic, envelope(
                    messageId, CompanyOdsAcceptance.STORE_ID, CompanyOdsAcceptance.marker(runId), receivedAt));
            evidence("produced phase=initial runId=" + runId + " topic=" + first.topic()
                    + " partition=" + first.partition() + " offset=" + first.offset()
                    + " sourceMessageId=" + messageId);
            List<ResultView> initial;
            List<ResultView> conflict;
            try (OdsKafkaIngestion ingestion = open(properties, configured.ingestion(), topic)) {
                initial = poll(ingestion, runId, "initial");
                RecordMetadata second = send(properties.getBootstrapServers(), topic, envelope(
                        messageId, "store-ods-conflict", CompanyOdsAcceptance.marker(runId), receivedAt));
                evidence("produced phase=conflict runId=" + runId + " topic=" + second.topic()
                        + " partition=" + second.partition() + " offset=" + second.offset()
                        + " sourceMessageId=" + messageId);
                conflict = poll(ingestion, runId, "conflict");
            }
            List<ResultView> replay;
            try (OdsKafkaIngestion again = open(properties, configured.ingestion(), topic)) {
                replay = pollReplay(again, runId);
            }
            long committed = committedOffsets(admin, group, topic);
            evidence("offset-committed runId=" + runId + " group=" + group + " topic=" + topic + " count=" + committed);
            MysqlView mysql = readMysql(configured.ingestion(), session, properties, expectedId, runId);
            Read dorisRead = CompanyOdsIndexProbe.query(properties, expectedId);
            IndexView dorisRow = dorisRead instanceof CompanyOdsIndexProbe.One one ? one.row() : null;
            evidence("doris phase=query runId=" + runId + " " + dorisSummary(dorisRead));
            String failure = CompanyOdsAcceptance.explain(new Observation(
                    runId,
                    true,
                    initial,
                    conflict,
                    replay,
                    mysql,
                    CompanyOdsIndexProbe.stateOf(dorisRead),
                    dorisRow,
                    committed));
            evidence("verdict runId=" + runId + " result=" + (failure.isEmpty() ? "pass" : "fail")
                    + (failure.isEmpty() ? "" : " reason=" + failure));
            return failure.isEmpty() ? 0 : 1;
        }
    }

    private static OdsKafkaIngestion open(OdsIngestionProperties properties, OdsIngestion ingestion, String topic) {
        Properties client = OdsIngestionConfiguration.consumerProperties(properties);
        Consumer<byte[], byte[]> consumer = new KafkaConsumer<>(client);
        try {
            return new OdsKafkaIngestion(
                    new NonCommittingKafkaPoller(consumer, topic), ingestion, properties.getPollTimeout());
        } catch (RuntimeException failure) {
            consumer.close();
            throw failure;
        }
    }

    private static List<ResultView> poll(OdsKafkaIngestion ingestion, String runId, String phase) {
        List<OdsIngestionResult> last = List.of();
        for (int attempt = 1; attempt <= POLL_ATTEMPTS; attempt++) {
            last = ingestion.pollOnce();
            evidence("poll runId=" + runId + " phase=" + phase + " attempt=" + attempt + " " + summary(last));
            if (!last.isEmpty()) {
                return views(last);
            }
        }
        return List.of();
    }

    private static List<ResultView> pollReplay(OdsKafkaIngestion ingestion, String runId) {
        List<OdsIngestionResult> combined = new ArrayList<>();
        for (int attempt = 1; attempt <= POLL_ATTEMPTS && combined.size() < 2; attempt++) {
            List<OdsIngestionResult> batch = ingestion.pollOnce();
            combined.addAll(batch);
            evidence("poll runId=" + runId + " phase=redelivery attempt=" + attempt + " " + summary(batch));
        }
        return views(combined);
    }

    private static MysqlView readMysql(
            OdsIngestion ingestion,
            OdsIngestionConfiguration.OdsMysqlSession session,
            OdsIngestionProperties properties,
            String ingestionId,
            String runId) {
        try {
            int count = countRows(session.connection(), properties.getMysqlDatabase(), properties.getMysqlTable(), ingestionId);
            OdsRawReadResult read = ingestion.association(ingestionId);
            if (read instanceof OdsRawReadResult.Failed) {
                evidence("mysql phase=query runId=" + runId + " result=failed");
                return failedMysql();
            }
            if (read instanceof OdsRawReadResult.Found found) {
                evidence("mysql phase=query runId=" + runId + " " + mysqlSummary(found.stored(), count));
                return mysqlView(found.stored(), count);
            }
            evidence("mysql phase=query runId=" + runId + " result=absent count=" + count);
            return new MysqlView(false, false, count, "", "", "", "", "", "", 0L, "", "", 0, "", "", null);
        } catch (SQLException exception) {
            evidence("mysql phase=query runId=" + runId + " detail=" + safe(exception));
            return failedMysql();
        }
    }

    private static int countRows(Connection connection, String database, String table, String ingestionId)
            throws SQLException {
        if (!IDENTIFIER.matcher(database).matches() || !IDENTIFIER.matcher(table).matches()) {
            throw new SQLException("ODS 表名无效");
        }
        String sql = "SELECT COUNT(*) FROM " + database + "." + table + " WHERE ingestion_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, ingestionId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    private static void createTopic(AdminClient admin, String topic) throws Exception {
        try {
            admin.describeTopics(List.of(topic)).topicNameValues().get(topic).get(20, TimeUnit.SECONDS);
            throw new IllegalStateException("验收 Topic 已存在: " + topic);
        } catch (ExecutionException exception) {
            if (!(exception.getCause() instanceof UnknownTopicOrPartitionException)) {
                throw exception;
            }
        }
        admin.createTopics(List.of(new NewTopic(topic, TOPIC_PARTITIONS, TOPIC_REPLICAS)))
                .all().get(20, TimeUnit.SECONDS);
        evidence("topic-created name=" + topic + " partitions=" + TOPIC_PARTITIONS + " replicas=" + TOPIC_REPLICAS);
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
            return admin.listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata().get(20, TimeUnit.SECONDS).keySet().stream()
                    .filter(partition -> topic.equals(partition.topic()))
                    .count();
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof GroupIdNotFoundException) {
                return 0;
            }
            evidence("offset-query detail=" + cause.getClass().getSimpleName());
            return -1;
        }
    }

    private static byte[] envelope(String messageId, String storeId, String marker, Instant receivedAt) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("sourceSystem", CompanyOdsAcceptance.SOURCE_SYSTEM);
        node.put("sourceMessageId", messageId);
        node.put("sourceEventId", CompanyOdsAcceptance.EVENT_ID);
        node.put("storeId", storeId);
        node.put("messageType", CompanyOdsAcceptance.MESSAGE_TYPE);
        node.put("receivedAt", receivedAt.toString());
        node.put("payloadFormat", CompanyOdsAcceptance.PAYLOAD_FORMAT);
        node.put("payloadText", marker);
        return node.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Properties adminProperties(String bootstrap) {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        properties.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, "20000");
        return properties;
    }

    private static List<ResultView> views(List<OdsIngestionResult> results) {
        List<ResultView> views = new ArrayList<>();
        for (OdsIngestionResult result : results) {
            views.add(new ResultView(result.kind(), result.ingestionId(), result.dorisCalled()));
        }
        return List.copyOf(views);
    }

    private static MysqlView mysqlView(OdsStoredRaw stored, int count) {
        String text = new String(stored.payload(), StandardCharsets.UTF_8);
        return new MysqlView(
                false,
                true,
                count,
                stored.ingestionId(),
                stored.sourceSystem(),
                stored.sourceMessageId(),
                stored.sourceEventId(),
                stored.storeId(),
                stored.messageType(),
                stored.receivedAt().toEpochMilli(),
                stored.payloadFormat(),
                text,
                stored.payloadByteLength(),
                stored.payloadSha256(),
                stored.rawPayloadReference(),
                stored.status());
    }

    private static MysqlView failedMysql() {
        return new MysqlView(true, false, 0, "", "", "", "", "", "", 0L, "", "", 0, "", "", null);
    }

    private static String summary(List<OdsIngestionResult> results) {
        StringBuilder text = new StringBuilder();
        text.append("count=").append(results.size());
        for (OdsIngestionResult result : results) {
            text.append(" kind=").append(result.kind())
                    .append(" ingestionId=").append(result.ingestionId())
                    .append(" dorisCalled=").append(result.dorisCalled());
        }
        return text.toString();
    }

    private static String mysqlSummary(OdsStoredRaw stored, int count) {
        return "count=" + count
                + " ingestionId=" + stored.ingestionId()
                + " sourceSystem=" + stored.sourceSystem()
                + " sourceMessageId=" + stored.sourceMessageId()
                + " sourceEventId=" + stored.sourceEventId()
                + " storeId=" + stored.storeId()
                + " messageType=" + stored.messageType()
                + " format=" + stored.payloadFormat()
                + " length=" + stored.payloadByteLength()
                + " sha256=" + stored.payloadSha256()
                + " status=" + stored.status();
    }

    private static String dorisSummary(Read read) {
        if (read instanceof CompanyOdsIndexProbe.One one) {
            IndexView row = one.row();
            return "state=" + DorisState.ONE
                    + " ingestionId=" + row.ingestionId()
                    + " sourceSystem=" + row.sourceSystem()
                    + " sourceMessageId=" + row.sourceMessageId()
                    + " sourceEventId=" + row.sourceEventId()
                    + " storeId=" + row.storeId()
                    + " messageType=" + row.messageType()
                    + " format=" + row.payloadFormat()
                    + " length=" + row.payloadByteLength()
                    + " sha256=" + row.payloadSha256()
                    + " reference=" + row.rawPayloadReference()
                    + " status=" + row.ingestionStatus();
        }
        if (read instanceof CompanyOdsIndexProbe.Empty) {
            return "state=" + DorisState.EMPTY;
        }
        if (read instanceof CompanyOdsIndexProbe.Duplicate duplicate) {
            return "state=" + DorisState.DUPLICATE + " count=" + duplicate.count();
        }
        if (read instanceof CompanyOdsIndexProbe.PermissionDenied denied) {
            return "state=" + DorisState.PERMISSION_DENIED + " code=" + denied.code();
        }
        if (read instanceof CompanyOdsIndexProbe.Failed failed) {
            return "state=" + DorisState.FAILED + " code=" + failed.code() + " stateCode=" + failed.state();
        }
        return "state=" + DorisState.FAILED;
    }

    private static String safe(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof SQLException sql) {
                return "SQLException code=" + sql.getErrorCode() + " state=" + sql.getSQLState();
            }
            current = current.getCause();
        }
        return exception.getClass().getSimpleName();
    }

    private static void evidence(String text) {
        System.out.println("ODS_ACCEPTANCE " + text);
    }
}
