package com.mtx.rdp.worker.exec;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * DEV_ONLY 常规 Worker 这一条 JDBC 连接的超时。
 * <pre>
 * 1. connectTimeout 和 socketTimeout 是 Connector/J 9.7.0 的网络参数，单位是毫秒。
 * 2. 普通语句超时是 {@link Statement#setQueryTimeout(int)}，单位是秒。它不作用于 {@code Connection.commit()}。
 * 3. Socket 超时限制套接字读取，包括 commit 往返。它不是语句取消。
 * 4. 只包装这条 Worker 连接，不修改其他模块的 JDBC 行为。
 * </pre>
 */
final class DevOnlyJdbcTimeouts {

    static final String CONNECT_TIMEOUT = "connectTimeout";

    static final String SOCKET_TIMEOUT = "socketTimeout";

    private DevOnlyJdbcTimeouts() {
    }

    static String jdbcUrl(WorkerTaskExecutionProperties properties) {
        return "jdbc:mysql://" + authority(properties.getHost()) + ":" + properties.getPort()
                + "/" + properties.getDatabase()
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC";
    }

    static Properties driverProperties(WorkerTaskExecutionProperties properties) {
        Properties client = new Properties();
        client.setProperty(CONNECT_TIMEOUT, Long.toString(properties.getConnectionTimeout().toMillis()));
        client.setProperty(SOCKET_TIMEOUT, Long.toString(properties.getSocketTimeout().toMillis()));
        return client;
    }

    static Connection limitStatements(Connection connection, int queryTimeoutSeconds) {
        if (connection == null) {
            throw new IllegalArgumentException("数据库连接不能为空");
        }
        if (queryTimeoutSeconds < 1) {
            throw new IllegalArgumentException("语句超时必须至少为 1 秒");
        }
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            Object value = invoke(connection, method, args);
            if (value instanceof Statement statement) {
                applyQueryTimeout(statement, queryTimeoutSeconds);
            }
            return value;
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static void applyQueryTimeout(Statement statement, int queryTimeoutSeconds) throws SQLException {
        try {
            statement.setQueryTimeout(queryTimeoutSeconds);
        } catch (SQLException exception) {
            try {
                statement.close();
            } catch (SQLException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    private static Object invoke(Connection connection, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(connection, args);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause == null) {
                throw exception;
            }
            throw cause;
        }
    }

    private static Object objectCall(Object proxy, String name, Object[] args) {
        return switch (name) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "DevOnlyJdbcTimeouts";
            default -> throw new UnsupportedOperationException(name);
        };
    }

    private static String authority(String host) {
        if ("::1".equals(host)) {
            return "[::1]";
        }
        return host;
    }
}
