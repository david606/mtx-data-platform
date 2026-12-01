package com.mtx.rdp.worker.ods;

import com.mtx.rdp.messaging.kafka.KafkaConsumerConfigurations;
import com.mtx.rdp.messaging.kafka.NonCommittingKafkaPoller;
import com.mtx.rdp.writer.doris.DorisBackend;
import com.mtx.rdp.writer.doris.DorisOdsIndexWriter;
import com.mtx.rdp.writer.doris.DorisWriterSettings;
import com.mtx.rdp.writer.ods.MysqlOdsRawRepository;
import com.mtx.rdp.writer.ods.OdsIngestion;
import com.mtx.rdp.writer.ods.OdsIndexPublisher;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 装配可选的 ODS 摄取。默认不创建连接，也不启动后台消费。
 */
@Configuration
@EnableConfigurationProperties(OdsIngestionProperties.class)
public class OdsIngestionConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.ods.ingestion", name = "enabled", havingValue = "true")
    public OdsMysqlSession odsMysqlSession(
            OdsIngestionProperties properties,
            ObjectProvider<ConnectionOpener> openers) {
        properties.requireReady();
        ConnectionOpener opener = openers.getIfAvailable(() -> OdsIngestionConfiguration::openDriverManager);
        Connection opened = opener.open(properties);
        if (opened == null) {
            throw new IllegalStateException("ODS 数据库连接不能为空");
        }
        return new OdsMysqlSession(limitStatements(opened, statementSeconds(properties)));
    }

    @Bean
    @ConditionalOnProperty(prefix = "mtx.rdp.ods.ingestion", name = "enabled", havingValue = "true")
    public MysqlOdsRawRepository odsRawRepository(OdsMysqlSession session, OdsIngestionProperties properties) {
        return new MysqlOdsRawRepository(session.connection(), properties.getMysqlDatabase(), properties.getMysqlTable());
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.ods.ingestion", name = "enabled", havingValue = "true")
    public DorisOdsIndexWriter odsIndexWriter(OdsIngestionProperties properties) {
        return DorisOdsIndexWriter.open(indexSettings(properties));
    }

    @Bean
    @ConditionalOnProperty(prefix = "mtx.rdp.ods.ingestion", name = "enabled", havingValue = "true")
    public OdsIngestion odsIngestion(MysqlOdsRawRepository repository, DorisOdsIndexWriter indexWriter) {
        OdsIndexPublisher publisher = indexWriter::write;
        return new OdsIngestion(repository, publisher);
    }

    /**
     * 正式 Worker 在 ODS 打开时创建这个 Consumer。单次验收显式关闭 configured-consumer，只为当次 Topic 另建 Consumer。
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.ods.ingestion", name = "enabled", havingValue = "true")
    @ConditionalOnProperty(prefix = "mtx.rdp.ods.ingestion", name = "configured-consumer", havingValue = "true",
            matchIfMissing = true)
    public OdsKafkaIngestion odsKafkaIngestion(
            OdsIngestionProperties properties,
            OdsIngestion ingestion,
            ObjectProvider<ByteConsumerOpener> openers) {
        Properties client = consumerProperties(properties);
        ByteConsumerOpener opener = openers.getIfAvailable(() -> OdsIngestionConfiguration::openKafkaConsumer);
        Consumer<byte[], byte[]> consumer = opener.open(client);
        try {
            return new OdsKafkaIngestion(
                    new NonCommittingKafkaPoller(consumer, properties.getTopic()), ingestion, properties.getPollTimeout());
        } catch (RuntimeException failure) {
            consumer.close();
            throw failure;
        }
    }

    /**
     * ODS 消费不提交 Offset。新组从最早位置读取，这样产生在启动前的消息不会被 latest 丢掉。
     */
    static Properties consumerProperties(OdsIngestionProperties properties) {
        Properties client = KafkaConsumerConfigurations.byteConsumer(
                properties.getBootstrapServers(),
                properties.getGroupId(),
                properties.getMaxPollRecords(),
                (int) properties.getRequestTimeout().toMillis());
        client.put(ConsumerConfig.CLIENT_ID_CONFIG, "mtx-rdp-ods");
        client.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        return client;
    }

    /**
     * 测试可以替换 MySQL 打开方式。
     */
    @FunctionalInterface
    public interface ConnectionOpener {

        Connection open(OdsIngestionProperties properties);
    }

    /**
     * 测试可以替换 Kafka 打开方式。
     */
    @FunctionalInterface
    public interface ByteConsumerOpener {

        Consumer<byte[], byte[]> open(Properties clientProperties);
    }

    /**
     * Spring 关闭时释放这条 ODS 连接。仓库本身不关闭它。
     */
    public static final class OdsMysqlSession implements AutoCloseable {

        private final Connection connection;

        OdsMysqlSession(Connection connection) {
            this.connection = connection;
        }

        Connection connection() {
            return connection;
        }

        @Override
        public void close() throws SQLException {
            connection.close();
        }
    }

    private static DorisWriterSettings indexSettings(OdsIngestionProperties properties) {
        List<DorisBackend> backends = DorisWriterSettings.parseBackends(properties.getDorisBeAllowlist());
        return new DorisWriterSettings(
                properties.getDorisFeHost(),
                properties.getDorisFeHttpPort(),
                properties.getDorisDatabase(),
                properties.getIndexTable(),
                properties.getDorisUsername(),
                properties.getDorisPassword(),
                backends,
                properties.getDorisRequestTimeout(),
                properties.getDorisMaxBatchRows());
    }

    private static Connection openDriverManager(OdsIngestionProperties properties) {
        String host = "::1".equals(properties.getMysqlHost()) ? "[::1]" : properties.getMysqlHost();
        String url = "jdbc:mysql://" + host + ":" + properties.getMysqlPort() + "/" + properties.getMysqlDatabase()
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC";
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties client = new Properties();
            client.setProperty("user", properties.getMysqlUser());
            client.setProperty("password", properties.getMysqlPassword());
            client.setProperty("connectTimeout", Long.toString(properties.getMysqlConnectTimeout().toMillis()));
            client.setProperty("socketTimeout", Long.toString(properties.getMysqlSocketTimeout().toMillis()));
            return DriverManager.getConnection(url, client);
        } catch (ClassNotFoundException | SQLException exception) {
            throw new IllegalStateException("连接 ODS MySQL 失败", exception);
        }
    }

    private static int statementSeconds(OdsIngestionProperties properties) {
        long seconds = properties.getMysqlStatementTimeout().toSeconds();
        if (seconds < 1 || seconds > Integer.MAX_VALUE) {
            throw new IllegalStateException("ODS 语句超时无效");
        }
        return (int) seconds;
    }

    private static Connection limitStatements(Connection connection, int queryTimeoutSeconds) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "equals" -> proxy == args[0];
                            case "toString" -> "OdsMysqlSession";
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    }
                    try {
                        Object value = method.invoke(connection, args);
                        if (value instanceof Statement statement) {
                            statement.setQueryTimeout(queryTimeoutSeconds);
                        }
                        return value;
                    } catch (InvocationTargetException exception) {
                        Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                        if (cause instanceof RuntimeException runtime) {
                            throw runtime;
                        }
                        if (cause instanceof Error error) {
                            throw error;
                        }
                        if (cause instanceof SQLException sql) {
                            throw sql;
                        }
                        throw exception;
                    }
                });
    }

    private static Consumer<byte[], byte[]> openKafkaConsumer(Properties clientProperties) {
        return new KafkaConsumer<>(clientProperties);
    }
}
