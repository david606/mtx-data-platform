package com.mtx.rdp.writer.doris;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 把 Pipeline 结构化结果写入 Doris。
 * <pre>
 * 1. 使用 Doris FE 的 HTTP Stream Load。不引入 Doris JDBC 或官方 Java 客户端。
 * 2. 单条写入和批量写入都只发送一次 JSON 数组，并设置 strip_outer_array。
 * 3. 一次加载最多跟随一次允许名单内的 BE 重定向。这是协议步骤，不是失败后的重放。
 * 4. 结果未知或部分成功后不再发送下一次请求，也不更换标签重试。
 * 5. 构造和 close 都不访问 Doris。默认配置不创建本对象。
 * 6. 不写入原始报文字节或结构化正文。字段只来自 DorisStructuredRecord。
 * </pre>
 */
public final class DorisStructuredRecordWriter implements WriterStage, AutoCloseable {

    static final String FAILED_PREFIX = "DORIS_FAILED:";

    static final String PARTIAL_PREFIX = "DORIS_PARTIAL:";

    static final String UNKNOWN_PREFIX = "DORIS_UNKNOWN:";

    private static final String RECEIPT_PREFIX = "doris:";

    private static final String LABEL_PREFIX = "wr-";

    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private static final DateTimeFormatter ACCEPTED_AT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private static final int HTTP_OK = 200;

    private static final int HTTP_SERVER_ERROR = 500;

    private static final int MAX_RESPONSE_CHARS = 65_536;

    private static final int MAX_DETAIL_CHARS = 120;

    private static final String STATUS_SUCCESS = "Success";

    private static final String STATUS_FAIL = "Fail";

    private static final String STATUS_PUBLISH_TIMEOUT = "Publish Timeout";

    private static final String STATUS_LABEL_EXISTS = "Label Already Exists";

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

    private final DorisWriterSettings settings;

    private final Clock clock;

    private final HttpClient client;

    private final AtomicBoolean closed = new AtomicBoolean();

    public static DorisStructuredRecordWriter open(DorisWriterSettings settings) {
        return open(settings, Clock.systemUTC());
    }

    static DorisStructuredRecordWriter open(DorisWriterSettings settings, Clock clock) {
        if (settings == null || clock == null) {
            throw new IllegalArgumentException("Doris Writer 配置不完整");
        }

        HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(settings.requestTimeout())
            .build();

        return new DorisStructuredRecordWriter(settings, clock, client);
    }

    private DorisStructuredRecordWriter(DorisWriterSettings settings, Clock clock, HttpClient client) {
        this.settings = settings;
        this.clock = clock;
        this.client = client;
    }

    @Override
    public WriteResult write(PipelineExecutionContext context, TransformedPayload accepted) {
        if (context == null || accepted == null) {
            return WriteResult.failed(FAILED_PREFIX + "写入输入不完整");
        }

        DorisStructuredRecord record;

        try {
            record = DorisStructuredRecord.fromPayload(context.executionId(), accepted, clock.instant());
        } catch (RuntimeException exception) {
            return WriteResult.failed(FAILED_PREFIX + exception.getMessage());
        }

        return toStageResult(writeBatch(LABEL_PREFIX + context.executionId(), List.of(record)));
    }

    /**
     * 发送一批已经映射好的记录。无论结果如何，本方法只发起这一次加载。
     */
    public DorisWriteOutcome writeBatch(String label, List<DorisStructuredRecord> records) {
        if (closed.get()) {
            return DorisWriteOutcome.failed(label == null ? "" : label, "写入器已关闭");
        }
        if (label == null || !LABEL.matcher(label).matches()) {
            return DorisWriteOutcome.failed("", "写入标签无效");
        }
        String rejection = rejectBatch(records);
        if (rejection != null) {
            return DorisWriteOutcome.failed(label, rejection);
        }
        if (closed.get()) {
            return DorisWriteOutcome.failed(label, "写入器已关闭");
        }
        byte[] body = encode(records).getBytes(StandardCharsets.UTF_8);
        return load(label, body, records.size());
    }

    public static boolean forbidsReplay(WriteResult result) {
        if (!(result instanceof WriteResult.Failed failed)) {
            return false;
        }
        return failed.detail().startsWith(UNKNOWN_PREFIX) || failed.detail().startsWith(PARTIAL_PREFIX);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        client.close();
    }

    private String rejectBatch(List<DorisStructuredRecord> records) {
        if (records == null || records.isEmpty()) {
            return "没有可写入的记录";
        }
        if (records.size() > settings.maxBatchRows()) {
            return "超过批量上限";
        }
        Set<String> seen = new HashSet<>();
        for (DorisStructuredRecord record : records) {
            if (record == null) {
                return "存在空记录";
            }
            if (!seen.add(record.executionId())) {
                return "同一批存在重复执行标识";
            }
        }
        return null;
    }

    private DorisWriteOutcome load(String label, byte[] body, int expectedRows) {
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
            if (connectFailure(exception)) { return DorisWriteOutcome.failed(label, "连接未建立"); }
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

    private WriteResult toStageResult(DorisWriteOutcome outcome) {
        if (outcome instanceof DorisWriteOutcome.Succeeded succeeded) {
            return WriteResult.accepted(RECEIPT_PREFIX + succeeded.label());
        }
        if (outcome instanceof DorisWriteOutcome.Partial partial) {
            return WriteResult.failed(PARTIAL_PREFIX + partial.detail());
        }
        if (outcome instanceof DorisWriteOutcome.Unknown unknown) {
            return WriteResult.failed(UNKNOWN_PREFIX + unknown.detail());
        }
        return WriteResult.failed(FAILED_PREFIX + ((DorisWriteOutcome.Failed) outcome).detail());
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

    private String encode(List<DorisStructuredRecord> records) {
        StringBuilder body = new StringBuilder();
        body.append('[');
        for (int index = 0; index < records.size(); index++) {
            if (index > 0) {
                body.append(',');
            }
            appendRecord(body, records.get(index));
        }
        body.append(']');
        return body.toString();
    }

    private void appendRecord(StringBuilder body, DorisStructuredRecord record) {
        body.append("{\"execution_id\":").append(quote(record.executionId()));
        body.append(",\"source_name\":").append(quote(record.sourceName()));
        body.append(",\"structured_text_byte_length\":").append(record.structuredTextByteLength());
        body.append(",\"structured_text_sha256\":").append(quote(record.structuredTextSha256()));
        body.append(",\"accepted_at\":").append(quote(ACCEPTED_AT.format(record.acceptedAt())));
        body.append('}');
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append(String.format("\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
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
