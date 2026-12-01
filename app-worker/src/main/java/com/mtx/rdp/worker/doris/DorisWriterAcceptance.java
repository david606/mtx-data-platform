package com.mtx.rdp.worker.doris;

import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.writer.doris.DorisStructuredRecord;
import com.mtx.rdp.writer.doris.DorisStructuredRecordWriter;
import com.mtx.rdp.writer.doris.DorisWriteOutcome;
import com.mtx.rdp.writer.doris.DorisWriterSettings;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Company Doris 的人工验收入口。
 * <pre>
 * 1. 环境变量 MTX_RDP_DORIS_WRITER_ACCEPTANCE 不是 true 时，不创建客户端，也不连接。
 * 2. 只发送一批两条合成记录。部分成功或结果未知后不再发送第二次。
 * 3. 不读取 DEV_ONLY 配置，不写业务库，也不执行 DDL。
 * </pre>
 */
public final class DorisWriterAcceptance {

    public static final String ACCEPTANCE_FLAG = "MTX_RDP_DORIS_WRITER_ACCEPTANCE";

    static final String FE_HOST = "MTX_RDP_DORIS_FE_HOST";

    static final String FE_HTTP_PORT = "MTX_RDP_DORIS_FE_HTTP_PORT";

    static final String DATABASE = "MTX_RDP_DORIS_WRITER_DATABASE";

    static final String TABLE = "MTX_RDP_DORIS_WRITER_TABLE";

    static final String USERNAME = "MTX_RDP_DORIS_WRITER_USER";

    static final String PASSWORD = "MTX_RDP_DORIS_WRITER_PASSWORD";

    static final String BACKENDS = "MTX_RDP_DORIS_BE_ALLOWLIST";

    static final String TIMEOUT = "MTX_RDP_DORIS_WRITER_TIMEOUT";

    private static final Instant ACCEPTED_AT = Instant.parse("2026-12-01T00:00:00Z");

    private static final int ACCEPTANCE_BATCH_LIMIT = 500;

    private static final int EXIT_COMPLETED = 0;

    private static final int EXIT_REFUSED = 2;

    private static final int EXIT_FAILED = 3;

    private static final int EXIT_STOPPED = 4;

    private DorisWriterAcceptance() {
    }

    public static void main(String[] args) {
        AcceptanceResult result = run(System.getenv());
        System.out.println(result.summary());
        System.exit(result.exitCode());
    }

    public static AcceptanceResult run(Map<String, String> environment) {
        if (environment == null || !"true".equals(environment.get(ACCEPTANCE_FLAG))) {
            return AcceptanceResult.refused("验收开关未打开，未连接 Doris");
        }
        try {
            DorisWriterSettings settings = settings(environment);
            try (DorisStructuredRecordWriter writer = DorisStructuredRecordWriter.open(settings)) {
                DorisWriteOutcome outcome = writer.writeBatch(label(), sample());
                if (outcome.forbidsReplay()) {
                    return AcceptanceResult.stopped(outcome);
                }
                if (outcome instanceof DorisWriteOutcome.Succeeded) {
                    return AcceptanceResult.completed(outcome);
                }
                return AcceptanceResult.failed(outcome);
            }
        } catch (RuntimeException exception) {
            return AcceptanceResult.refused(exception.getMessage());
        }
    }

    private static DorisWriterSettings settings(Map<String, String> environment) {
        return new DorisWriterSettings(
                value(environment, FE_HOST),
                port(environment.get(FE_HTTP_PORT)),
                value(environment, DATABASE),
                value(environment, TABLE),
                value(environment, USERNAME),
                value(environment, PASSWORD),
                DorisWriterSettings.parseBackends(value(environment, BACKENDS)),
                timeout(environment.get(TIMEOUT)),
                ACCEPTANCE_BATCH_LIMIT);
    }

    private static List<DorisStructuredRecord> sample() {
        return List.of(sample("acc-1", "order=1"), sample("acc-2", "order=2"));
    }

    private static DorisStructuredRecord sample(String executionId, String text) {
        return DorisStructuredRecord.fromPayload(
                executionId,
                new TransformedPayload(text.getBytes(StandardCharsets.UTF_8), "doris-acceptance", text),
                ACCEPTED_AT);
    }

    private static String label() {
        return "accept-" + UUID.randomUUID();
    }

    private static String value(Map<String, String> environment, String name) {
        String value = environment.get(name);
        return value == null ? "" : value;
    }

    private static int port(String text) {
        try {
            return Integer.parseInt(text == null ? "" : text.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Doris FE 端口无效");
        }
    }

    private static Duration timeout(String text) {
        if (text == null || text.isBlank()) {
            return Duration.ofSeconds(30);
        }
        String value = text.trim();
        try {
            if (value.endsWith("ms")) {
                return Duration.ofMillis(Long.parseLong(value.substring(0, value.length() - 2).trim()));
            }
            if (value.endsWith("s")) {
                return Duration.ofSeconds(Long.parseLong(value.substring(0, value.length() - 1).trim()));
            }
            return Duration.parse(value);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("Doris 请求超时无效");
        }
    }

    public record AcceptanceResult(Kind kind, String summary, int exitCode) {

        public static AcceptanceResult refused(String detail) {
            return new AcceptanceResult(Kind.REFUSED, "未连接 Doris：" + safe(detail), EXIT_REFUSED);
        }

        public static AcceptanceResult completed(DorisWriteOutcome outcome) {
            return new AcceptanceResult(Kind.COMPLETED, describe(outcome), EXIT_COMPLETED);
        }

        public static AcceptanceResult failed(DorisWriteOutcome outcome) {
            return new AcceptanceResult(Kind.FAILED, describe(outcome), EXIT_FAILED);
        }

        public static AcceptanceResult stopped(DorisWriteOutcome outcome) {
            return new AcceptanceResult(Kind.STOPPED, "已停止，未重放：" + describe(outcome), EXIT_STOPPED);
        }

        private static String describe(DorisWriteOutcome outcome) {
            return outcome.getClass().getSimpleName() + " label=" + outcome.label();
        }

        private static String safe(String detail) {
            if (detail == null || detail.isBlank()) {
                return "Doris Writer 验收没有执行";
            }
            return detail;
        }
    }

    public enum Kind {
        REFUSED,
        COMPLETED,
        FAILED,
        STOPPED
    }
}
