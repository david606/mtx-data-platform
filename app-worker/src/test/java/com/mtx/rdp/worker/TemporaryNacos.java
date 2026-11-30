package com.mtx.rdp.worker;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 只创建并删除本次测试自己的 Nacos 容器，不改已有容器。
 */
final class TemporaryNacos implements AutoCloseable {

    private static final String IMAGE = "nacos/nacos-server:v3.0.3";

    private static final int NACOS_CLIENT_GRPC_OFFSET = 1000;

    private final String containerName;

    private final int apiPort;

    private final int consolePort;

    private final int grpcPort;

    private final String token;

    private final String identityValue;

    private final String adminPassword;

    final String namespace = "mtx-rdp-development";

    final String adminUsername;

    final String adminPasswordForApp;

    final String workerUsername;

    final String workerPasswordForApp;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private final ObjectMapper json = new ObjectMapper();

    private String accessToken;

    private TemporaryNacos(
            String containerName,
            int apiPort,
            int consolePort,
            int grpcPort,
            String token,
            String identityValue,
            String adminPassword,
            String adminUsername,
            String adminPasswordForApp,
            String workerUsername,
            String workerPasswordForApp) {
        this.containerName = containerName;
        this.apiPort = apiPort;
        this.consolePort = consolePort;
        this.grpcPort = grpcPort;
        this.token = token;
        this.identityValue = identityValue;
        this.adminPassword = adminPassword;
        this.adminUsername = adminUsername;
        this.adminPasswordForApp = adminPasswordForApp;
        this.workerUsername = workerUsername;
        this.workerPasswordForApp = workerPasswordForApp;
    }

    static TemporaryNacos start() throws Exception {
        String suffix = Long.toHexString(System.nanoTime());
        int apiPort = freeApiPort();
        TemporaryNacos server = new TemporaryNacos(
                "mtx-rdp-nacos-stagec-" + suffix,
                apiPort,
                freePort(),
                apiPort + NACOS_CLIENT_GRPC_OFFSET,
                token(),
                secret(24),
                secret(24),
                "admin-reader-" + suffix,
                secret(24),
                "worker-reader-" + suffix,
                secret(24));
        server.runContainer();
        try {
            server.waitUntilReady();
            server.initialize();
        } catch (RuntimeException | IOException | InterruptedException failure) {
            server.close();
            throw failure;
        }
        return server;
    }

    String serverAddr() {
        return "127.0.0.1:" + apiPort;
    }

    void publish(String namespaceId, String dataId, String content) throws Exception {
        form("/nacos/v3/admin/cs/config", true, new String[] {
                "dataId", dataId,
                "group", "MTX_RDP",
                "groupName", "MTX_RDP",
                "namespaceId", namespaceId,
                "type", "yaml",
                "content", content
        });
    }

    void prepareReadableNamespace(String namespaceId, String role, String[] dataIds) throws Exception {
        form("/v3/console/core/namespace", false, new String[] {
                "customNamespaceId", namespaceId,
                "namespaceName", namespaceId
        });
        for (String dataId : dataIds) {
            form("/nacos/v3/auth/permission", true, new String[] {
                    "role", role,
                    "resource", namespaceId + ":MTX_RDP:config/" + dataId,
                    "action", "r"
            });
            publish(namespaceId, dataId, "mtx:\n  rdp:\n    config:\n      source: common\n");
        }
    }

    void delete(String namespaceId, String dataId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + apiPort + "/nacos/v3/admin/cs/config"
                        + "?dataId=" + encode(dataId)
                        + "&groupName=MTX_RDP&namespaceId=" + encode(namespaceId)))
                .timeout(Duration.ofSeconds(10))
                .DELETE();
        send(authorized(builder));
    }

    @Override
    public void close() {
        try {
            new ProcessBuilder("docker", "rm", "-f", containerName)
                    .redirectErrorStream(true)
                    .start()
                    .waitFor(30, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // 清理失败由测试输出里的容器名继续处理，不把令牌写进异常。
        }
    }

    private void runContainer() throws Exception {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.add("run");
        command.add("-d");
        command.add("--name");
        command.add(containerName);
        command.add("-e");
        command.add("MODE=standalone");
        command.add("-e");
        command.add("NACOS_AUTH_ENABLE=true");
        command.add("-e");
        command.add("NACOS_AUTH_TOKEN=" + token);
        command.add("-e");
        command.add("NACOS_AUTH_IDENTITY_KEY=serverIdentity");
        command.add("-e");
        command.add("NACOS_AUTH_IDENTITY_VALUE=" + identityValue);
        command.add("-p");
        command.add("127.0.0.1:" + apiPort + ":8848");
        command.add("-p");
        command.add("127.0.0.1:" + consolePort + ":8080");
        command.add("-p");
        command.add("127.0.0.1:" + grpcPort + ":9848");
        command.add(IMAGE);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IllegalStateException("临时 Nacos 容器启动失败: " + redact(output));
        }
    }

    private void waitUntilReady() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (System.nanoTime() < deadline) {
            if (stateReady("http://127.0.0.1:" + apiPort + "/nacos/v3/console/server/state")
                    || stateReady("http://127.0.0.1:" + consolePort + "/v3/console/server/state")) {
                return;
            }
            Thread.sleep(1000);
        }
        throw new IllegalStateException("临时 Nacos 未在 90 秒内就绪: " + redact(containerLogs()));
    }

    private boolean stateReady(String url) {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 && response.body().contains("3.0.3");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException failure) {
            return false;
        }
    }

    private void initialize() throws Exception {
        form("/nacos/v3/auth/user/admin", false, new String[] {"password", adminPassword});
        accessToken = login("nacos", adminPassword);
        form("/v3/console/core/namespace", false, new String[] {
                "customNamespaceId", namespace,
                "namespaceName", namespace
        });
        createReader(adminUsername, adminPasswordForApp, "admin-reader-role", new String[] {
                "mtx-rdp-common.yaml", "mtx-rdp-admin.yaml"
        });
        createReader(workerUsername, workerPasswordForApp, "worker-reader-role", new String[] {
                "mtx-rdp-common.yaml", "mtx-rdp-worker.yaml"
        });
        publish(namespace, "mtx-rdp-common.yaml", """
                mtx:
                  rdp:
                    config:
                      source: common
                    sample:
                      owner: common
                      shared: from-common
                """);
        publish(namespace, "mtx-rdp-admin.yaml", """
                mtx:
                  rdp:
                    config:
                      source: admin
                    sample:
                      owner: admin
                """);
        publish(namespace, "mtx-rdp-worker.yaml", """
                mtx:
                  rdp:
                    config:
                      source: worker
                    sample:
                      owner: worker
                """);
    }

    private void createReader(String username, String password, String role, String[] dataIds) throws Exception {
        form("/nacos/v3/auth/user", true, new String[] {"username", username, "password", password});
        form("/nacos/v3/auth/role", true, new String[] {"role", role, "username", username});
        for (String dataId : dataIds) {
            form("/nacos/v3/auth/permission", true, new String[] {
                    "role", role,
                    "resource", namespace + ":MTX_RDP:config/" + dataId,
                    "action", "r"
            });
        }
    }

    private String login(String username, String password) throws Exception {
        String body = form("/nacos/v3/auth/user/login", false, new String[] {
                "username", username,
                "password", password
        });
        JsonNode node = json.readTree(body);
        JsonNode tokenNode = node.get("accessToken");
        if (tokenNode == null && node.get("data") != null) {
            tokenNode = node.get("data").get("accessToken");
        }
        if (tokenNode == null || tokenNode.asText().isBlank()) {
            throw new IllegalStateException("登录响应没有 accessToken");
        }
        return tokenNode.asText();
    }

    private String form(String path, boolean onApi, String[] pairs) throws Exception {
        String base = onApi
                ? "http://127.0.0.1:" + apiPort + path
                : "http://127.0.0.1:" + consolePort + path;
        if (path.startsWith("/nacos/") || path.startsWith("/v3/auth")) {
            base = "http://127.0.0.1:" + apiPort + (path.startsWith("/nacos/") ? path : "/nacos" + path);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encodePairs(pairs)));
        return send(accessToken == null ? builder.build() : authorized(builder));
    }

    private HttpRequest authorized(HttpRequest.Builder builder) {
        String separator = builder.build().uri().getQuery() == null ? "?" : "&";
        URI uri = URI.create(builder.build().uri() + separator + "accessToken=" + encode(accessToken));
        return HttpRequest.newBuilder(builder.build(), (name, value) -> true)
                .uri(uri)
                .build();
    }

    private String send(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Nacos 请求失败 status=" + response.statusCode()
                    + " body=" + redact(response.body()));
        }
        return response.body();
    }

    private String containerLogs() throws Exception {
        Process process = new ProcessBuilder("docker", "logs", containerName)
                .redirectErrorStream(true)
                .start();
        String logs = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor(10, TimeUnit.SECONDS);
        return logs;
    }

    private String redact(String text) {
        if (text == null) {
            return "";
        }
        return text.replace(token, "***")
                .replace(identityValue, "***")
                .replace(adminPassword, "***")
                .replace(adminPasswordForApp, "***")
                .replace(workerPasswordForApp, "***");
    }

    private static String encodePairs(String[] pairs) {
        StringBuilder body = new StringBuilder();
        for (int index = 0; index < pairs.length; index += 2) {
            if (index > 0) {
                body.append('&');
            }
            body.append(encode(pairs[index])).append('=').append(encode(pairs[index + 1]));
        }
        return body.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static int freeApiPort() throws IOException {
        int lowest = 1024;
        int highest = 65535 - NACOS_CLIENT_GRPC_OFFSET;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 64; attempt++) {
            int apiPort = random.nextInt(lowest, highest + 1);
            int grpcPort = Math.addExact(apiPort, NACOS_CLIENT_GRPC_OFFSET);
            if (grpcPort > 65535) {
                continue;
            }
            if (bothBindable(apiPort, grpcPort)) {
                return apiPort;
            }
        }
        throw new IOException("没有可用的 Nacos API 与 gRPC 端口对");
    }

    private static boolean bothBindable(int apiPort, int grpcPort) {
        try (ServerSocket api = new ServerSocket();
                ServerSocket grpc = new ServerSocket()) {
            api.bind(new InetSocketAddress("127.0.0.1", apiPort));
            grpc.bind(new InetSocketAddress("127.0.0.1", grpcPort));
            return true;
        } catch (IOException busy) {
            return false;
        }
    }

    private static String token() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String secret(int length) {
        byte[] bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String readText(Path path) throws IOException {
        if (!Files.exists(path)) {
            return "";
        }
        return Files.readString(path);
    }
}
