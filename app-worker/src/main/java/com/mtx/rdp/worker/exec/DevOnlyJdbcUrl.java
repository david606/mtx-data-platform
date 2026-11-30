package com.mtx.rdp.worker.exec;

/**
 * 只解析本项目使用的单主机 {@code jdbc:mysql://} 地址。
 * 解析不了的形式直接拒绝，不按默认端口或默认库猜测。
 */
final class DevOnlyJdbcUrl {

    private static final String PREFIX = "jdbc:mysql://";

    private DevOnlyJdbcUrl() {
    }

    static Parsed read(String url) {
        if (url == null || url.isBlank()) {
            return Parsed.reject("JDBC URL 为空");
        }
        int query = url.indexOf('?');
        String withoutQuery = query < 0 ? url : url.substring(0, query);
        if (!withoutQuery.startsWith(PREFIX)) {
            return Parsed.reject("JDBC URL 不是可解析的 jdbc:mysql 单主机形式");
        }
        String rest = withoutQuery.substring(PREFIX.length());
        if (rest.indexOf(',') >= 0) {
            return Parsed.reject("JDBC URL 包含多个主机");
        }
        if (rest.indexOf('@') >= 0) {
            return Parsed.reject("JDBC URL 含有用户信息，无法可靠解析");
        }
        if (rest.startsWith("address=")) {
            return Parsed.reject("JDBC URL 使用 address 属性，无法可靠解析");
        }
        String host;
        String portAndPath;
        if (rest.startsWith("[")) {
            int end = rest.indexOf(']');
            if (end <= 1) {
                return Parsed.reject("JDBC URL 的 IPv6 主机不完整");
            }
            host = rest.substring(1, end);
            portAndPath = rest.substring(end + 1);
        } else {
            int slash = rest.indexOf('/');
            String hostPort = slash < 0 ? rest : rest.substring(0, slash);
            int colon = hostPort.lastIndexOf(':');
            if (colon <= 0) {
                return Parsed.reject("JDBC URL 没有明确端口");
            }
            if (hostPort.indexOf(':') != colon) {
                return Parsed.reject("JDBC URL 的 IPv6 主机必须使用方括号");
            }
            host = hostPort.substring(0, colon);
            portAndPath = rest.substring(colon);
        }
        if (!portAndPath.startsWith(":")) {
            return Parsed.reject("JDBC URL 没有明确端口");
        }
        int slash = portAndPath.indexOf('/');
        if (slash < 0) {
            return Parsed.reject("JDBC URL 没有数据库名");
        }
        String portText = portAndPath.substring(1, slash);
        String database = portAndPath.substring(slash + 1);
        if (database.isEmpty()) {
            return Parsed.reject("JDBC URL 没有数据库名");
        }
        int port = port(portText);
        if (port < 0) {
            return Parsed.reject("JDBC URL 端口无法解析");
        }
        return new Parsed(true, host, port, database, "JDBC URL 可解析");
    }

    private static int port(String portText) {
        if (portText.isEmpty() || portText.length() > 5 || (portText.length() > 1 && portText.charAt(0) == '0')) {
            return -1;
        }
        int value = 0;
        for (int index = 0; index < portText.length(); index++) {
            char digit = portText.charAt(index);
            if (digit < '0' || digit > '9') {
                return -1;
            }
            value = value * 10 + (digit - '0');
        }
        return value;
    }

    record Parsed(boolean understood, String host, int port, String database, String reason) {

        Parsed {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("JDBC URL 解析说明不能为空");
            }
        }

        private static Parsed reject(String reason) {
            return new Parsed(false, null, -1, null, reason);
        }
    }
}
