package com.mtx.rdp.writer.doris;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 一次 Doris HTTP Stream Load。
 * <pre>
 * 1. 供结构化结果 Writer 和 ODS 索引 Writer 共用。分类规则保持一致。
 * 2. 最多跟随一次允许名单内的 BE 重定向。这不是失败后的重放。
 * 3. 超时、传输中断、Publish Timeout 和 Label Already Exists 都是结果未知。
 * </pre>
 */
final class DorisStreamLoadSupport {

    static {
        /*
         * Doris FE 拒绝没有 Expect: 100-continue 的 Stream Load。
         * JDK HttpClient 默认禁止该头，必须在创建客户端之前放开。
         */
        String allowed = System.getProperty("jdk.httpclient.allowRestrictedHeaders", "");
        if (!allowed.toLowerCase(java.util.Locale.ROOT).contains("expect")) {
            System.setProperty(
                    "jdk.httpclient.allowRestrictedHeaders",
                    allowed.isBlank() ? "expect" : allowed + ",expect");
        }
    }

    static HttpClient client(java.time.Duration timeout) {
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(timeout)
                .build();
    }


    private static final int HTTP_OK = 200;

    private static final int HTTP_SERVER_ERROR = 500;

    private static final int MAX_RESPONSE_CHARS = 65_536;

    private static final int MAX_DETAIL_CHARS = 120;

    private static final String STATUS_SUCCESS = "Success";

    private static final String STATUS_FAIL = "Fail";

    private static final String STATUS_PUBLISH_TIMEOUT = "Publish Timeout";

    private static final String STATUS_LABEL_EXISTS = "Label Already Exists";

    private final DorisWriterSettings settings;

    private final HttpClient client;

    DorisStreamLoadSupport(DorisWriterSettings settings, HttpClient client) {
        this.settings = settings;
        this.client = client;
    }

    DorisWriteOutcome load(String label, byte[] body, int expectedRows) {
        URI target = URI.create("http://" + settings.feHost() + ":" + settings.feHttpPort()
                + "/api/" + settings.database() + "/" + settings.table() + "/_stream_load");
        try {
            HttpResponse<byte[]> response = send(target, label, body);
            if (isRedirect(response.statusCode())) {
                response = send(redirectTarget(response), label, body);
            }
            return interpret(label, response.statusCode(), responseText(response), expectedRows);
        } catch (RedirectRejected rejected) {
            return DorisWriteOutcome.failed(label, rejected.getMessage());
        } catch (HttpTimeoutException exception) {
            return DorisWriteOutcome.unknown(label, "请求超时，结果未知");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return DorisWriteOutcome.unknown(label, "等待响应时被中断，结果未知");
        } catch (IOException exception) {
            if (connectFailure(exception)) {
                return DorisWriteOutcome.failed(label, "连接未建立");
            }
            return DorisWriteOutcome.unknown(label, "传输中断，结果未知");
        }
    }

    private HttpResponse<byte[]> send(URI target, String label, byte[] body) throws IOException, InterruptedException {
        long timeoutSeconds = Math.max(1, settings.requestTimeout().toSeconds());
        HttpRequest request = HttpRequest.newBuilder(target)
                .timeout(settings.requestTimeout())
                .header("Authorization", authorization())
                .header("Expect", "100-continue")
                .header("Content-Type", "application/json")
                .header("label", label)
                .header("format", "json")
                .header("strip_outer_array", "true")
                .header("timeout", Long.toString(timeoutSeconds))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private URI redirectTarget(HttpResponse<byte[]> response) throws RedirectRejected {
        String location = response.headers().firstValue("location").orElse("");
        if (location.isBlank()) {
            throw new RedirectRejected("Doris 重定向缺少 Location");
        }
        URI uri;
        try {
            uri = URI.create(location);
        } catch (IllegalArgumentException exception) {
            throw new RedirectRejected("Doris 重定向地址无效");
        }
        if (!"http".equals(uri.getScheme())) {
            throw new RedirectRejected("Doris 重定向协议不被允许");
        }
        if (uri.getHost() == null || uri.getPort() <= 0) {
            throw new RedirectRejected("Doris 重定向地址无效");
        }
        boolean allowed = false;
        for (DorisBackend backend : settings.backends()) {
            if (backend.matches(uri.getHost(), uri.getPort())) {
                allowed = true;
                break;
            }
        }
        if (!allowed) {
            throw new RedirectRejected("Doris 重定向目标不在配置的 BE 范围内");
        }
        try {
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getRawPath(), uri.getRawQuery(), null);
        } catch (URISyntaxException exception) {
            throw new RedirectRejected("Doris 重定向地址无效");
        }
    }

    private DorisWriteOutcome interpret(String label, int httpStatus, String body, int expectedRows) {
        if (body.isBlank()) {
            return DorisWriteOutcome.unknown(label, "响应正文无法确认写入结果");
        }
        String status = jsonString(body, "Status");
        long loaded = jsonLong(body, "NumberLoadedRows");
        long filtered = jsonLong(body, "NumberFilteredRows");
        if (STATUS_PUBLISH_TIMEOUT.equals(status) || STATUS_LABEL_EXISTS.equals(status)) {
            return DorisWriteOutcome.unknown(label, "Doris 状态为 " + status);
        }
        if (status.isBlank() || loaded < 0 || filtered < 0) {
            return DorisWriteOutcome.unknown(label, "响应缺少可确认的状态或行数");
        }
        if (httpStatus >= HTTP_SERVER_ERROR) {
            return DorisWriteOutcome.unknown(label, "Doris HTTP " + httpStatus);
        }
        if (httpStatus != HTTP_OK) {
            return DorisWriteOutcome.failed(label, "Doris HTTP " + httpStatus);
        }
        if (STATUS_SUCCESS.equals(status) && filtered == 0 && loaded == expectedRows) {
            return DorisWriteOutcome.succeeded(label, loaded);
        }
        if (loaded > 0) {
            return DorisWriteOutcome.partial(label, loaded, filtered, redact(detailWithMessage(
                    "已加载 " + loaded + " 行，过滤 " + filtered + " 行", body)));
        }
        if (STATUS_FAIL.equals(status)) {
            return DorisWriteOutcome.failed(label, redact(detailWithMessage("Doris 拒绝了本次写入", body)));
        }
        return DorisWriteOutcome.unknown(label, "无法归类的 Doris 状态");
    }

    private String authorization() {
        String token = settings.username() + ":" + settings.password();
        return "Basic " + Base64.getEncoder().encodeToString(token.getBytes(StandardCharsets.UTF_8));
    }

    private static String detailWithMessage(String base, String body) {
        String message = jsonString(body, "Message");
        if (message.isBlank()) {
            message = jsonString(body, "msg");
        }
        if (message.isBlank()) {
            return base;
        }
        return base + ":" + message;
    }

    private String redact(String text) {
        String cleaned = text.replace(settings.password(), "***");
        if (cleaned.length() <= MAX_DETAIL_CHARS) {
            return cleaned;
        }
        return cleaned.substring(0, MAX_DETAIL_CHARS);
    }

    private static String responseText(HttpResponse<byte[]> response) {
        String text = new String(response.body(), StandardCharsets.UTF_8);
        if (text.length() <= MAX_RESPONSE_CHARS) {
            return text;
        }
        return text.substring(0, MAX_RESPONSE_CHARS);
    }

    private static boolean connectFailure(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof ConnectException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 307 || status == 308;
    }

    private static String jsonString(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyAt = json.indexOf(marker);
        if (keyAt < 0) {
            return "";
        }
        int colon = json.indexOf(':', keyAt + marker.length());
        int quote = colon < 0 ? -1 : json.indexOf('"', colon + 1);
        int end = quote < 0 ? -1 : json.indexOf('"', quote + 1);
        if (end < 0) {
            return "";
        }
        return json.substring(quote + 1, end);
    }

    private static long jsonLong(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyAt = json.indexOf(marker);
        if (keyAt < 0) {
            return -1;
        }
        int colon = json.indexOf(':', keyAt + marker.length());
        if (colon < 0) {
            return -1;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == start) {
            return -1;
        }
        return Long.parseLong(json.substring(start, end));
    }

    private static final class RedirectRejected extends Exception {

        private RedirectRejected(String message) {
            super(message);
        }
    }
}
