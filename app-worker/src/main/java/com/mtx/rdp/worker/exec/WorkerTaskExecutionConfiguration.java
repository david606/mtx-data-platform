package com.mtx.rdp.worker.exec;

import com.mtx.rdp.connector.memory.InMemoryMessageConnector;
import com.mtx.rdp.core.payload.RawPayloadStore;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8StructureTransform;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;
import com.mtx.rdp.writer.payload.MysqlRawPayloadStore;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Properties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 按配置装配已有的 DEV_ONLY 执行组件。
 * <pre>
 * 1. 只有 mtx.rdp.exec.enabled=true 才打开连接。手动验收开关不参与。
 * 2. 装配失败时关闭已经打开的连接，不启动执行线程。
 * 3. Pipeline 是内存四阶段，不是 Doris 写入，也不是 Kafka 消费。
 * 4. 没有调用方提供的预期摘要时不领取任务。
 * </pre>
 */
@Configuration
@EnableConfigurationProperties(WorkerTaskExecutionProperties.class)
public class WorkerTaskExecutionConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.exec", name = "enabled", havingValue = "true")
    public WorkerTaskExecution workerTaskExecution(
            WorkerTaskExecutionProperties properties,
            ObjectProvider<ConnectionOpener> openers,
            ObjectProvider<PayloadDigestCheck> digestChecks) {
        properties.requireReady();
        PayloadDigestCheck digests = digestChecks.getIfAvailable();
        if (digests == null) {
            throw new IllegalStateException("未提供预期摘要来源，不领取任务");
        }
        ConnectionOpener opener = openers.getIfAvailable(
                () -> WorkerTaskExecutionConfiguration::openDriverManager);
        Connection connection = opener.open(properties);
        if (connection == null) {
            throw new IllegalStateException("数据库连接不能为空");
        }
        try {
            DevOnlyExecTaskStore tasks = new DevOnlyExecTaskStore(connection);
            DevOnlyExecLaunchGuard.Decision target = DevOnlyJdbcTarget.inspect(connection);
            if (!target.allowed()) {
                throw new IllegalStateException(target.reason());
            }
            RawPayloadStore payloads = new MysqlRawPayloadStore(connection, properties.getPayloadTable());
            DevOnlyExecWorker worker = new DevOnlyExecWorker(
                    tasks,
                    payloads,
                    memoryPipeline(),
                    digests,
                    WorkerTaskExecution.SOURCE_NAME,
                    Clock.systemUTC());
            return new WorkerTaskExecution(worker, properties, tasks::discardConnection);
        } catch (RuntimeException failure) {
            closeQuietly(connection, properties.getPassword(), failure);
            throw failure;
        }
    }

    /**
     * 测试可以替换打开方式。没有替换时才使用 DriverManager。
     */
    @FunctionalInterface
    public interface ConnectionOpener {

        Connection open(WorkerTaskExecutionProperties properties);
    }

    private static Connection openDriverManager(WorkerTaskExecutionProperties properties) {
        String url = "jdbc:mysql://" + authority(properties.getHost()) + ":" + properties.getPort()
                + "/" + properties.getDatabase()
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC";
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties client = new Properties();
            client.setProperty("user", properties.getUser());
            client.setProperty("password", properties.getPassword());
            return DriverManager.getConnection(url, client);
        } catch (ClassNotFoundException | SQLException exception) {
            throw new IllegalStateException(
                    "连接本机 DEV_ONLY MySQL 失败: " + redact(exception.getMessage(), properties.getPassword()),
                    exception);
        }
    }

    private static String authority(String host) {
        if ("::1".equals(host)) {
            return "[::1]";
        }
        return host;
    }

    private static void closeQuietly(Connection connection, String password, RuntimeException failure) {
        try {
            connection.close();
        } catch (SQLException exception) {
            failure.addSuppressed(new IllegalStateException(
                    "关闭 DEV_ONLY 连接失败: " + redact(exception.getMessage(), password), exception));
        }
    }

    static String redact(String message, String password) {
        if (message == null) {
            return "";
        }
        if (password == null || password.isEmpty()) {
            return message;
        }
        return message.replace(password, "***");
    }

    private static SinglePassPipeline memoryPipeline() {
        return new SinglePassPipeline(
                new InMemoryMessageConnector(),
                new Utf8StructureTransform(),
                new RequiredStructureCheck(),
                new InMemoryRecordWriter());
    }
}
