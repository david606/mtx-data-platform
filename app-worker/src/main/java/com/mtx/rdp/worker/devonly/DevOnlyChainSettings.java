package com.mtx.rdp.worker.devonly;

import com.mtx.rdp.common.LocalAddressGuard;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.writer.devonly.DorisBeEndpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 开发测试连接参数。口令只来自调用方给出的环境，不写死在代码里。
 */
public record DevOnlyChainSettings(
    String kafkaBootstrap,
    String mysqlHost,
    int mysqlPort,
    String mysqlDatabase,
    String mysqlUser,
    String mysqlPassword,
    String dorisHost,
    int dorisHttpPort,
    int dorisQueryPort,
    String dorisDatabase,
    String dorisUser,
    String dorisPassword,
    List<DorisBeEndpoint> dorisBeTargets) {

    public static final String MYSQL_USER = "MTX_RDP_DEV_MYSQL_USER";
    public static final String MYSQL_PASSWORD = "MTX_RDP_DEV_MYSQL_PASSWORD";
    public static final String DORIS_USER = "MTX_RDP_DEV_DORIS_USER";
    public static final String DORIS_PASSWORD = "MTX_RDP_DEV_DORIS_PASSWORD";
    public static final String PLACEMENT = "MTX_RDP_DEV_PLACEMENT";
    public static final String LOCAL_PLACEMENT = "LOCAL";

    public DevOnlyChainSettings {
        mysqlDatabase = DevOnlyDatabaseName.require(mysqlDatabase);
        dorisDatabase = DevOnlyDatabaseName.require(dorisDatabase);
        rejectRoot(mysqlUser, "MySQL");
        rejectRoot(dorisUser, "Doris");
        if (mysqlPassword == null || mysqlPassword.isBlank() || dorisPassword == null || dorisPassword.isBlank()) {
            throw new IllegalArgumentException("MySQL 和 Doris 密码不能为空");
        }
        if (dorisBeTargets == null || dorisBeTargets.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个 Doris BE 地址");
        }
        dorisBeTargets = List.copyOf(dorisBeTargets);
    }

    public static List<String> missingCredentialNames(Map<String, String> environment) {
        List<String> missing = new ArrayList<>();
        addIfBlank(missing, environment, MYSQL_USER);
        addIfBlank(missing, environment, MYSQL_PASSWORD);
        addIfBlank(missing, environment, DORIS_USER);
        addIfBlank(missing, environment, DORIS_PASSWORD);
        return List.copyOf(missing);
    }

    public static DevOnlyChainSettings from(Map<String, String> environment) {
        List<String> missing = missingCredentialNames(environment);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("缺少环境变量: " + String.join(", ", missing));
        }
        String kafkaBootstrap = required(environment, "MTX_RDP_DEV_KAFKA_BOOTSTRAP");
        String mysqlHost = required(environment, "MTX_RDP_DEV_MYSQL_HOST");
        String dorisHost = required(environment, "MTX_RDP_DEV_DORIS_HOST");
        String dorisBe = required(environment, "MTX_RDP_DEV_DORIS_BE");
        if (LOCAL_PLACEMENT.equals(environment.get(PLACEMENT))) {
            requireLocalAddress("MySQL", () -> LocalAddressGuard.requireHost("MySQL", mysqlHost));
            requireLocalAddress("Kafka", () -> LocalAddressGuard.requireBootstrap("Kafka", kafkaBootstrap));
            requireLocalAddress("Doris FE", () -> LocalAddressGuard.requireHost("Doris FE", dorisHost));
            requireLocalAddress("Doris BE", () -> LocalAddressGuard.requireAllowlist("Doris BE", dorisBe));
        }
        return new DevOnlyChainSettings(
            kafkaBootstrap,
            mysqlHost,
            integer(environment, "MTX_RDP_DEV_MYSQL_PORT"),
            value(environment, "MTX_RDP_DEV_MYSQL_DATABASE", "mtx_rdp_dev_only"),
            environment.get(MYSQL_USER),
            environment.get(MYSQL_PASSWORD),
            dorisHost,
            integer(environment, "MTX_RDP_DEV_DORIS_HTTP_PORT"),
            integer(environment, "MTX_RDP_DEV_DORIS_QUERY_PORT"),
            value(environment, "MTX_RDP_DEV_DORIS_DATABASE", "mtx_rdp_dev_only"),
            environment.get(DORIS_USER),
            environment.get(DORIS_PASSWORD),
            beTargets(dorisBe));
    }

    private static void requireLocalAddress(String name, Runnable check) {
        try {
            check.run();
        } catch (PlatformConfigurationException exception) {
            throw new IllegalArgumentException("local 的 " + name + " 只能使用 127.0.0.1", exception);
        }
    }

    private static void addIfBlank(List<String> missing, Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            missing.add(name);
        }
    }

    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少环境变量: " + name);
        }
        return value;
    }

    private static String value(Map<String, String> environment, String name, String fallback) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value;
    }

    private static List<DorisBeEndpoint> beTargets(String raw) {
        List<DorisBeEndpoint> targets = new ArrayList<>();
        for (String item : raw.split(",")) {
            String token = item.trim();
            int colon = token.lastIndexOf(':');
            if (colon <= 0 || colon == token.length() - 1) {
                throw new IllegalArgumentException("Doris BE 地址无效");
            }
            int port;
            try {
                port = Integer.parseInt(token.substring(colon + 1));
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Doris BE 地址无效");
            }
            targets.add(new DorisBeEndpoint(token.substring(0, colon), port));
        }
        return targets;
    }

    private static int integer(Map<String, String> environment, String name) {
        String value = required(environment, name);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("环境变量不是整数: " + name);
        }
    }

    private static void rejectRoot(String username, String product) {
        if (username == null || username.isBlank() || "root".equalsIgnoreCase(username)) {
            throw new IllegalArgumentException(product + " 应用账号不能为空，也不能使用 root");
        }
    }
}
