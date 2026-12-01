package com.mtx.rdp.writer.doris;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 把 ODS 索引写入独立的 Doris 表。
 * <pre>
 * 1. 使用与结构化结果 Writer 相同的 Stream Load 分类。不写入原始正文。
 * 2. 标签就是 ingestion_id。结果未知或部分成功后，调用方不得更换身份再写。
 * 3. 构造和 close 都不访问 Doris。
 * </pre>
 */
public final class DorisOdsIndexWriter implements AutoCloseable {

    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private static final DateTimeFormatter RECEIVED_AT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

    private final DorisWriterSettings settings;

    private final HttpClient client;

    private final AtomicBoolean closed = new AtomicBoolean();

    public static DorisOdsIndexWriter open(DorisWriterSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("Doris ODS 索引配置不完整");
        }
        return new DorisOdsIndexWriter(settings, DorisStreamLoadSupport.client(settings.requestTimeout()));
    }

    private DorisOdsIndexWriter(DorisWriterSettings settings, HttpClient client) {
        this.settings = settings;
        this.client = client;
    }

    public DorisWriteOutcome write(DorisOdsIndexRecord record) {
        if (closed.get()) {
            return DorisWriteOutcome.failed("", "写入器已关闭");
        }
        if (record == null || !LABEL.matcher(record.ingestionId()).matches()) {
            return DorisWriteOutcome.failed("", "写入标签无效");
        }
        byte[] body = encode(record).getBytes(StandardCharsets.UTF_8);
        return new DorisStreamLoadSupport(settings, client).load(record.ingestionId(), body, 1);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        client.close();
    }

    private static String encode(DorisOdsIndexRecord record) {
        StringBuilder body = new StringBuilder();
        body.append("[{\"ingestion_id\":").append(quote(record.ingestionId()));
        body.append(",\"source_system\":").append(quote(record.sourceSystem()));
        body.append(",\"source_message_id\":").append(quote(record.sourceMessageId()));
        body.append(",\"source_event_id\":").append(quote(record.sourceEventId()));
        body.append(",\"store_id\":").append(quote(record.storeId()));
        body.append(",\"message_type\":").append(quote(record.messageType()));
        body.append(",\"received_at\":").append(quote(RECEIVED_AT.format(record.receivedAt())));
        body.append(",\"payload_format\":").append(quote(record.payloadFormat()));
        body.append(",\"payload_byte_length\":").append(record.payloadByteLength());
        body.append(",\"payload_sha256\":").append(quote(record.payloadSha256()));
        body.append(",\"raw_payload_reference\":").append(quote(record.rawPayloadReference()));
        body.append(",\"ingestion_status\":").append(quote(record.ingestionStatus()));
        body.append("}]");
        return body.toString();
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
}
