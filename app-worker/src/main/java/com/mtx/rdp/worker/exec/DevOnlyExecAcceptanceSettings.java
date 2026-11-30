package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.exec.ExecTaskDraft;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.worker.devonly.DevOnlyDatabaseName;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 手动验收入口的显式参数。未设置专用开关时不能连接数据库。
 * <pre>
 * 1. 必须同时给出 LOCAL、DEV_ONLY、回环地址、3306 和 mtx_rdp_dev_only。
 * 2. 账号和口令只来自调用方环境。本对象的文本不包含口令。
 * 3. 环境变量不是数据库权限隔离。权限仍以数据库授权为准。
 * </pre>
 */
public final class DevOnlyExecAcceptanceSettings {

    public static final String ENABLED = "MTX_RDP_DEV_EXEC_ACCEPTANCE";

    public static final String PLACEMENT = "MTX_RDP_DEV_EXEC_PLACEMENT";

    public static final String SCOPE = "MTX_RDP_DEV_EXEC_SCOPE";

    public static final String REQUEST_KEY = "MTX_RDP_DEV_EXEC_REQUEST_KEY";

    public static final String TASK_TYPE = "MTX_RDP_DEV_EXEC_TASK_TYPE";

    public static final String PAYLOAD = "MTX_RDP_DEV_EXEC_PAYLOAD";

    private final String host;

    private final int port;

    private final String database;

    private final String user;

    private final String password;

    private final String requestKey;

    private final String taskType;

    private final byte[] payload;

    private DevOnlyExecAcceptanceSettings(
            String host,
            int port,
            String database,
            String user,
            String password,
            String requestKey,
            String taskType,
            byte[] payload) {
        this.host = host;
        this.port = port;
        this.database = database;
        this.user = user;
        this.password = password;
        this.requestKey = requestKey;
        this.taskType = taskType;
        this.payload = payload.clone();
    }

    public static DevOnlyExecAcceptanceSettings from(Map<String, String> environment) {
        if (environment == null || !"true".equals(environment.get(ENABLED))) {
            throw new IllegalArgumentException("DEV_ONLY 验收未显式打开");
        }
        if (!"LOCAL".equals(environment.get(PLACEMENT))) {
            throw new IllegalArgumentException("placement 不是 LOCAL");
        }
        if (!"DEV_ONLY".equals(environment.get(SCOPE))) {
            throw new IllegalArgumentException("scope 不是 DEV_ONLY");
        }
        String host = required(environment, "MTX_RDP_DEV_MYSQL_HOST");
        if (!"127.0.0.1".equals(host) && !"localhost".equals(host) && !"::1".equals(host)) {
            throw new IllegalArgumentException("验收只允许本机回环地址");
        }
        int port = integer(environment, "MTX_RDP_DEV_MYSQL_PORT");
        if (port != DevOnlyExecLaunchGuard.LOCAL_PORT) {
            throw new IllegalArgumentException("端口不是 3306");
        }
        String database = DevOnlyDatabaseName.require(required(environment, "MTX_RDP_DEV_MYSQL_DATABASE"));
        String user = required(environment, "MTX_RDP_DEV_MYSQL_USER");
        if (user.isBlank()) {
            throw new IllegalArgumentException("缺少环境变量: MTX_RDP_DEV_MYSQL_USER");
        }
        if ("root".equalsIgnoreCase(user)) {
            throw new IllegalArgumentException("验收不能使用 root");
        }
        String password = required(environment, "MTX_RDP_DEV_MYSQL_PASSWORD");
        if (password.isBlank()) {
            throw new IllegalArgumentException("缺少环境变量: MTX_RDP_DEV_MYSQL_PASSWORD");
        }
        String requestKey = required(environment, REQUEST_KEY);
        String taskType = required(environment, TASK_TYPE);
        String payloadText = environment.get(PAYLOAD);
        if (!environment.containsKey(PAYLOAD) || payloadText == null) {
            throw new IllegalArgumentException("未提供测试原文");
        }
        byte[] payload = payloadText.getBytes(StandardCharsets.UTF_8);
        new ExecTaskDraft(requestKey, taskType, RawPayloadRef.generate());
        return new DevOnlyExecAcceptanceSettings(
                host, port, database, user, password, requestKey, taskType, payload);
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String database() {
        return database;
    }

    public String user() {
        return user;
    }

    public String password() {
        return password;
    }

    public String requestKey() {
        return requestKey;
    }

    public String taskType() {
        return taskType;
    }

    public byte[] payload() {
        return payload.clone();
    }

    @Override
    public String toString() {
        return "DevOnlyExecAcceptanceSettings[host=" + host + ", port=" + port
                + ", database=" + database + ", user=" + user + ", requestKey=" + requestKey
                + ", taskType=" + taskType + ", payloadLength=" + payload.length + "]";
    }

    private static String required(Map<String, String> environment, String name) {
        String found = environment.get(name);
        if (found == null || found.isEmpty()) {
            throw new IllegalArgumentException("缺少环境变量: " + name);
        }
        return found;
    }

    private static int integer(Map<String, String> environment, String name) {
        String found = required(environment, name);
        try {
            return Integer.parseInt(found);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("环境变量不是整数: " + name);
        }
    }
}
