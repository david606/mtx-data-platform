package com.mtx.rdp.writer.doris;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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

        HttpClient client = DorisStreamLoadSupport.client(settings.requestTimeout());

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
        return new DorisStreamLoadSupport(settings, client).load(label, body, expectedRows);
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
}
