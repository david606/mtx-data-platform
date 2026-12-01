package com.mtx.rdp.worker.exec;

import com.mtx.rdp.connector.memory.InMemoryMessageConnector;
import com.mtx.rdp.core.pipeline.WriterStage;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8StructureTransform;
import com.mtx.rdp.worker.doris.DorisWriterConfiguration;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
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
import org.springframework.context.annotation.Import;

/**
 * 按配置装配已有的 DEV_ONLY 执行组件。
 * <pre>
 * 1. 只有 mtx.rdp.exec.enabled=true 才打开连接。手动验收开关不参与。
 * 2. 装配失败时关闭已经打开的连接，不启动执行线程。
 * 3. Pipeline 仍是连接、转换、质量和写入四阶段。Writer 使用容器里唯一的 WriterStage。
 * 4. 预期长度和 SHA-256 来自探针行的同一次读取，不另要摘要 Bean。
 * </pre>
 */
@Configuration
@EnableConfigurationProperties(WorkerTaskExecutionProperties.class)
@Import(DorisWriterConfiguration.class)
public class WorkerTaskExecutionConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "mtx.rdp.exec", name = "enabled", havingValue = "true")
    public WorkerTaskExecution workerTaskExecution(
            WorkerTaskExecutionProperties properties,
            WriterStage writer,
            ObjectProvider<ConnectionOpener> openers) {
        properties.requireReady();
        ConnectionOpener opener = openers.getIfAvailable(
                () -> WorkerTaskExecutionConfiguration::openDriverManager);
        Connection opened = opener.open(properties);
        if (opened == null) {
            throw new IllegalStateException("数据库连接不能为空");
        }
        Connection connection = DevOnlyJdbcTimeouts.limitStatements(opened, properties.statementTimeoutSeconds());
        try {
            DevOnlyExecTaskStore tasks = new DevOnlyExecTaskStore(connection);
            DevOnlyExecLaunchGuard.Decision target = DevOnlyJdbcTarget.inspect(connection);
            if (!target.allowed()) {
                throw new IllegalStateException(target.reason());
            }
            MysqlRawPayloadStore payloads = new MysqlRawPayloadStore(connection, properties.getPayloadTable());
            DevOnlyExecWorker worker = new DevOnlyExecWorker(
                    tasks,
                    payloads,
                    pipeline(writer),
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
        String url = DevOnlyJdbcTimeouts.jdbcUrl(properties);
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties client = DevOnlyJdbcTimeouts.driverProperties(properties);
            client.setProperty("user", properties.getUser());
            client.setProperty("password", properties.getPassword());
            return DriverManager.getConnection(url, client);
        } catch (ClassNotFoundException | SQLException exception) {
            throw new IllegalStateException(
                    "连接本机 DEV_ONLY MySQL 失败: " + redact(exception.getMessage(), properties.getPassword()),
                    exception);
        }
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

    private static SinglePassPipeline pipeline(WriterStage writer) {
        if (writer == null) {
            throw new IllegalStateException("Pipeline Writer 未装配");
        }
        return new SinglePassPipeline(
                new InMemoryMessageConnector(),
                new Utf8StructureTransform(),
                new RequiredStructureCheck(),
                writer);
    }
}
