package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCompletion;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.exec.DevOnlyRunningRead;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrity;
import com.mtx.rdp.writer.payload.MysqlRawPayloadStore;
import com.mysql.cj.conf.ConnectionUrl;
import com.mysql.cj.conf.HostInfo;
import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.jdbc.JdbcPropertySetImpl;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class DevOnlyJdbcTimeoutTest {

    private static final Instant MOMENT = Instant.parse("2026-11-30T12:00:00Z");

    @Test
    void driverPropertiesUseConnectorjMillisecondTimeouts() {
        WorkerTaskExecutionProperties properties = readyProperties();
        Properties client = DevOnlyJdbcTimeouts.driverProperties(properties);
        client.setProperty("user", properties.getUser());
        client.setProperty("password", properties.getPassword());
        String url = DevOnlyJdbcTimeouts.jdbcUrl(properties);

        assertFalse(url.contains("connectTimeout"));
        assertFalse(url.contains("socketTimeout"));
        assertFalse(client.getProperty("user").isBlank());
        ConnectionUrl parsed = ConnectionUrl.getConnectionUrlInstance(url, client);
        HostInfo host = parsed.getMainHost();
        JdbcPropertySetImpl parsedProperties = new JdbcPropertySetImpl();
        parsedProperties.initializeProperties(host.exposeAsProperties());

        assertEquals(5_000, parsedProperties.getIntegerProperty(PropertyKey.connectTimeout).getValue());
        assertEquals(30_000, parsedProperties.getIntegerProperty(PropertyKey.socketTimeout).getValue());
        assertEquals(Integer.valueOf(5_000), Integer.valueOf(host.exposeAsProperties().getProperty(
                PropertyKey.connectTimeout.getKeyName())));
        assertEquals("30000", host.exposeAsProperties().getProperty(PropertyKey.socketTimeout.getKeyName()));
    }

    @Test
    void everyWorkerStatementReceivesTheConfiguredQueryTimeout() throws Exception {
        Recorder recorder = new Recorder();
        Connection connection = DevOnlyJdbcTimeouts.limitStatements(recorder.connection(), 30);
        DevOnlyExecTaskStore tasks = new DevOnlyExecTaskStore(connection);
        MysqlRawPayloadStore payloads = new MysqlRawPayloadStore(connection, "dev_only_raw_payload_probe");

        DevOnlyRunningRead running = tasks.readRunning();
        ExecClaimResult claimed = tasks.claim("00112233-4455-4677-8899-aabbccddeeff", MOMENT);
        ExecCompleteResult completed = tasks.complete(new ExecCompletion(
                RawPayloadRef.generate(),
                "00112233-4455-4677-8899-aabbccddeeff",
                ExecTaskStatus.FAILED,
                "PAYLOAD_READ",
                "按引用读取失败",
                null,
                null,
                null,
                MOMENT));
        DevOnlyRawPayloadIntegrity integrity = payloads.readIntegrity(RawPayloadRef.generate());
        try (Statement created = connection.createStatement();
                PreparedStatement called = connection.prepareCall("SELECT 1")) {
            assertEquals(30, created.getQueryTimeout());
            assertEquals(30, called.getQueryTimeout());
        }

        assertInstanceOf(DevOnlyRunningRead.Found.class, running);
        assertInstanceOf(ExecClaimResult.None.class, claimed);
        assertInstanceOf(ExecCompleteResult.Completed.class, completed);
        assertInstanceOf(DevOnlyRawPayloadIntegrity.Absent.class, integrity);
        assertTrue(recorder.sql.stream().anyMatch(sql -> sql.contains("status = 'RUNNING'") && !sql.contains("FOR UPDATE")));
        assertTrue(recorder.sql.stream().anyMatch(sql -> sql.contains("FOR UPDATE SKIP LOCKED")));
        assertTrue(recorder.sql.stream().anyMatch(sql -> sql.contains("UPDATE mtx_rdp_dev_only.dev_only_exec_task")));
        assertTrue(recorder.sql.stream().anyMatch(sql -> sql.contains("UPDATE mtx_rdp_dev_only.dev_only_exec_attempt")));
        assertTrue(recorder.sql.stream().anyMatch(sql -> sql.contains("dev_only_raw_payload_probe")
                && sql.contains("payload_sha256")));
        assertEquals(recorder.sql.size() + 1, recorder.queryTimeouts.size());
        assertTrue(recorder.queryTimeouts.stream().allMatch(timeout -> timeout == 30));
        assertTrue(recorder.sql.stream().noneMatch(sql -> sql.contains("SET status = 'RUNNING'")));
    }

    @Test
    void nonPositiveTimeoutsFailStartupValidation() {
        WorkerTaskExecutionProperties connection = readyProperties();
        connection.setConnectionTimeout(Duration.ZERO);
        assertTrue(assertThrows(IllegalStateException.class, connection::requireReady).getMessage().contains("连接建立超时"));

        WorkerTaskExecutionProperties socket = readyProperties();
        socket.setSocketTimeout(Duration.ofMillis((long) Integer.MAX_VALUE + 1));
        assertTrue(assertThrows(IllegalStateException.class, socket::requireReady).getMessage().contains("Socket 超时"));

        WorkerTaskExecutionProperties statement = readyProperties();
        statement.setStatementTimeout(Duration.ofMillis(1_500));
        assertTrue(assertThrows(IllegalStateException.class, statement::requireReady).getMessage().contains("整数秒"));
    }

    private static WorkerTaskExecutionProperties readyProperties() {
        WorkerTaskExecutionProperties properties = new WorkerTaskExecutionProperties();
        properties.setEnabled(true);
        properties.setHost("127.0.0.1");
        properties.setPort(3306);
        properties.setDatabase("mtx_rdp_dev_only");
        properties.setUser("mtx_rdp_dev");
        properties.setPassword("not-the-real-password");
        properties.setIdleInterval(Duration.ofSeconds(1));
        properties.setConnectionTimeout(Duration.ofSeconds(5));
        properties.setStatementTimeout(Duration.ofSeconds(30));
        properties.setSocketTimeout(Duration.ofSeconds(30));
        return properties;
    }

    private static final class Recorder {

        private final List<String> sql = new ArrayList<>();

        private final List<Integer> queryTimeouts = new ArrayList<>();

        private boolean autoCommit = true;

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "getAutoCommit" -> autoCommit;
                            case "setAutoCommit" -> {
                                autoCommit = (Boolean) args[0];
                                yield null;
                            }
                            case "prepareStatement" -> statement(String.valueOf(args[0]), false);
                            case "prepareCall" -> statement(String.valueOf(args[0]), true);
                            case "createStatement" -> statement("createStatement", false);
                            case "commit", "rollback", "close" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        private PreparedStatement statement(String text, boolean callable) {
            if (!"createStatement".equals(text)) {
                sql.add(text);
            }
            int[] timeout = new int[1];
            Class<?> type = callable ? CallableStatement.class : PreparedStatement.class;
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[] {type},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "setQueryTimeout" -> {
                                timeout[0] = (Integer) args[0];
                                queryTimeouts.add(timeout[0]);
                                yield null;
                            }
                            case "getQueryTimeout" -> timeout[0];
                            case "setString", "setBytes", "setTimestamp", "setInt", "setNull", "close" -> null;
                            case "executeUpdate" -> 1;
                            case "executeQuery" -> emptyRows();
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        private static ResultSet emptyRows() {
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "next" -> false;
                            case "close" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        private static Object objectCall(Object proxy, String name, Object[] args) {
            return switch (name) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "recorder";
                default -> throw new UnsupportedOperationException(name);
            };
        }
    }
}
