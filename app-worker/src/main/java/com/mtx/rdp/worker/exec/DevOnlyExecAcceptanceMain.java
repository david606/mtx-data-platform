package com.mtx.rdp.worker.exec;

import com.mtx.rdp.connector.memory.InMemoryMessageConnector;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8StructureTransform;
import com.mtx.rdp.worker.devonly.DevOnlyRawPayloadProbeSettings;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;
import com.mtx.rdp.writer.payload.MysqlRawPayloadStore;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Properties;

/**
 * 手动运行 DEV_ONLY 验收。WorkerApplication 不调用本类。
 */
public final class DevOnlyExecAcceptanceMain {

    private DevOnlyExecAcceptanceMain() {
    }

    public static void main(String[] args) {
        DevOnlyExecAcceptanceSettings settings;
        try {
            settings = DevOnlyExecAcceptanceSettings.from(System.getenv());
        } catch (IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            System.exit(2);
            return;
        }
        int code = launch(settings);
        System.exit(code);
    }

    static int launch(DevOnlyExecAcceptanceSettings settings) {
        Connection connection = connect(settings);
        boolean close = true;
        try {
            MysqlRawPayloadStore payloads = new MysqlRawPayloadStore(
                    connection, DevOnlyRawPayloadProbeSettings.TABLE);
            DevOnlyExecAcceptanceReport report = new DevOnlyExecAcceptance().run(new DevOnlyExecAcceptance.Command(
                    true,
                    "LOCAL",
                    "DEV_ONLY",
                    settings.host(),
                    settings.port(),
                    settings.database(),
                    settings.requestKey(),
                    settings.taskType(),
                    settings.payload(),
                    new DevOnlyExecTaskStore(connection),
                    payloads,
                    payloads,
                    pipeline(),
                    Clock.systemUTC()));
            close = report.connectionReusable();
            System.out.print(report.toDisplayString());
            if (report.stage() == DevOnlyExecAcceptanceReport.Stage.VERIFIED
                    || report.stage() == DevOnlyExecAcceptanceReport.Stage.OBSERVED) {
                return 0;
            }
            return 1;
        } finally {
            if (close) {
                close(connection, settings.password());
            }
        }
    }

    private static SinglePassPipeline pipeline() {
        return new SinglePassPipeline(
                new InMemoryMessageConnector(),
                new Utf8StructureTransform(),
                new RequiredStructureCheck(),
                new InMemoryRecordWriter());
    }

    private static Connection connect(DevOnlyExecAcceptanceSettings settings) {
        String url = "jdbc:mysql://" + settings.host() + ":" + settings.port() + "/" + settings.database()
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC";
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties properties = new Properties();
            properties.setProperty("user", settings.user());
            properties.setProperty("password", settings.password());
            return DriverManager.getConnection(url, properties);
        } catch (ClassNotFoundException | SQLException exception) {
            throw new IllegalStateException("连接本机 DEV_ONLY MySQL 失败: "
                    + redact(exception.getMessage(), settings.password()), exception);
        }
    }

    private static void close(Connection connection, String password) {
        try {
            connection.close();
        } catch (SQLException exception) {
            System.err.println("关闭验收连接失败: " + redact(exception.getMessage(), password));
        }
    }

    private static String redact(String message, String password) {
        if (message == null) {
            return "";
        }
        if (password == null || password.isEmpty()) {
            return message;
        }
        return message.replace(password, "***");
    }
}
