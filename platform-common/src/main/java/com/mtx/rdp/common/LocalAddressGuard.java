package com.mtx.rdp.common;

import java.util.function.Function;

/**
 * local Profile 的地址隔离。只接受 127.0.0.1，不解析 DNS，也不建立连接。
 */
public final class LocalAddressGuard {

    public static final String LOOPBACK = "127.0.0.1";

    private LocalAddressGuard() {
    }

    public static void requireHost(String name, String host) {
        if (!LOOPBACK.equals(host)) {
            throw new PlatformConfigurationException(message(name));
        }
    }

    public static void requireBootstrap(String name, String value) {
        requireListedHosts(name, value);
    }

    public static void requireAllowlist(String name, String value) {
        requireListedHosts(name, value);
    }

    public static void requireOptionalHost(String name, String host) {
        if (host == null || host.isBlank()) {
            return;
        }
        requireHost(name, host.trim());
    }

    public static void requireOptionalEndpoint(String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        requireListedHosts(name, value);
    }

    /**
     * 核对 local 进程里开发基础设施以外的地址。
     * company 不调用这些限制。空白表示该入口未配置，不因此改去读取另一套环境。
     */
    public static void requireLocalProcess(DevelopmentPlacement placement, Function<String, String> properties) {
        if (placement != DevelopmentPlacement.LOCAL) {
            return;
        }
        requireOptionalHost("Doris Writer FE", properties.apply("mtx.rdp.doris.writer.fe-host"));
        requireOptionalEndpoint("Doris Writer BE", properties.apply("mtx.rdp.doris.writer.be-allowlist"));
        requireOptionalHost("ODS MySQL", properties.apply("mtx.rdp.ods.ingestion.mysql-host"));
        requireOptionalHost("ODS Doris FE", properties.apply("mtx.rdp.ods.ingestion.doris-fe-host"));
        requireOptionalEndpoint("ODS Doris BE", properties.apply("mtx.rdp.ods.ingestion.doris-be-allowlist"));
        requireOptionalEndpoint("ODS Kafka", properties.apply("mtx.rdp.ods.ingestion.bootstrap-servers"));
        requireOptionalEndpoint("Kafka 消费者", properties.apply("mtx.rdp.kafka.consumer.bootstrap-servers"));
        requireOptionalHost("执行连接", properties.apply("mtx.rdp.exec.host"));
    }

    private static void requireListedHosts(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new PlatformConfigurationException(message(name));
        }
        boolean present = false;
        for (String item : value.split(",")) {
            String token = item.trim();
            if (token.isEmpty()) {
                continue;
            }
            present = true;
            if (!LOOPBACK.equals(hostOf(token))) {
                throw new PlatformConfigurationException(message(name));
            }
        }
        if (!present) {
            throw new PlatformConfigurationException(message(name));
        }
    }

    private static String hostOf(String token) {
        int colon = token.lastIndexOf(':');
        if (colon < 0) {
            return token;
        }
        return token.substring(0, colon);
    }

    private static String message(String name) {
        return "local 的 " + name + " 只能使用 127.0.0.1";
    }
}
