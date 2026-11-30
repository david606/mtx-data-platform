package com.mtx.rdp.worker.exec;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

/**
 * 不连接数据库的 JDBC 替身。只回答启动准入会读取的元数据。
 */
final class DevOnlyJdbcConnectionDouble {

    private DevOnlyJdbcConnectionDouble() {
    }

    static Connection open(String url) {
        return open(url, "mtx_rdp_dev_only", false, false, false, false);
    }

    static Connection open(
            String url,
            String catalog,
            boolean closed,
            boolean closedThrows,
            boolean catalogThrows,
            boolean metadataThrows) {
        DatabaseMetaData metadata = metadata(url, metadataThrows);
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "isClosed" -> {
                    if (closedThrows) {
                        throw new SQLException("closed unreadable");
                    }
                    yield closed;
                }
                case "getCatalog" -> {
                    if (catalogThrows) {
                        throw new SQLException("catalog unreadable");
                    }
                    yield catalog;
                }
                case "getMetaData" -> {
                    if (metadataThrows) {
                        throw new SQLException("metadata unreadable");
                    }
                    yield metadata;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static DatabaseMetaData metadata(String url, boolean metadataThrows) {
        if (metadataThrows) {
            return null;
        }
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            if ("getURL".equals(method.getName())) {
                if (url == null) {
                    return null;
                }
                if ("throw".equals(url)) {
                    throw new SQLException("url unreadable");
                }
                return url;
            }
            throw new UnsupportedOperationException(method.getName());
        };
        return (DatabaseMetaData) Proxy.newProxyInstance(
                DatabaseMetaData.class.getClassLoader(), new Class<?>[] {DatabaseMetaData.class}, handler);
    }

    private static Object objectCall(Object proxy, String name, Object[] args) {
        return switch (name) {
            case "toString" -> "jdbc-double";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(name);
        };
    }
}
