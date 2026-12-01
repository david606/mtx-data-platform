package com.mtx.rdp.worker.ods;

import com.mtx.rdp.core.ods.OdsIngestionId;
import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.writer.ods.OdsIngestionResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 一次 Company ODS 验收的判定。每次 runId 对应独立 Topic，历史消息不能充当本次结果。
 */
final class CompanyOdsAcceptance {

    static final String TOPIC_PREFIX = "mtx.rdp.ods.raw-message.acceptance.";

    static final String SOURCE_SYSTEM = "ods-acceptance";

    static final String EVENT_ID = "ods-acceptance-event";

    static final String STORE_ID = "store-ods-acceptance";

    static final String MESSAGE_TYPE = "ods.acceptance";

    static final String PAYLOAD_FORMAT = "utf-8";

    private static final Pattern RUN_ID = Pattern.compile("r[0-9a-f]{32}");

    private static final String DIGEST_ALGORITHM = "SHA-256";

    private CompanyOdsAcceptance() {
    }

    static String newRunId() {
        return "r" + UUID.randomUUID().toString().replace("-", "");
    }

    static String topic(String runId) {
        return TOPIC_PREFIX + requireRunId(runId);
    }

    static String messageId(String runId) {
        return "ods-acceptance-" + requireRunId(runId);
    }

    static String marker(String runId) {
        return "ODS_COMPANY_ACCEPTANCE_" + messageId(runId);
    }

    static String ingestionId(String runId) {
        return OdsIngestionId.fromSource(SOURCE_SYSTEM, messageId(runId));
    }

    /**
     * 返回失败原因。空字符串表示本次验收通过。
     */
    static String explain(Observation observation) {
        if (observation == null || observation.runId() == null || !RUN_ID.matcher(observation.runId()).matches()) {
            return "run-id";
        }
        String runId = observation.runId();
        String expectedId = ingestionId(runId);
        if (!observation.produced()) {
            return "not-produced";
        }
        String initial = phase(observation.initial(), expectedId, OdsIngestionResult.Kind.INDEXED, true);
        if (initial != null) {
            return initial;
        }
        String conflict = phase(observation.conflict(), expectedId, OdsIngestionResult.Kind.CONFLICT, false);
        if (conflict != null) {
            return "conflict-" + conflict;
        }
        if (observation.replay().size() != 2) {
            return unexpected(observation.replay(), expectedId) ? "unexpected-message" : "replay-count";
        }
        ResultView replayed = observation.replay().get(0);
        ResultView drifted = observation.replay().get(1);
        if (!expectedId.equals(replayed.ingestionId()) || !expectedId.equals(drifted.ingestionId())) {
            return "unexpected-message";
        }
        if (replayed.kind() != OdsIngestionResult.Kind.ALREADY_INDEXED || replayed.dorisCalled()
                || drifted.kind() != OdsIngestionResult.Kind.CONFLICT || drifted.dorisCalled()) {
            return "replay-mismatch";
        }
        String mysql = mysql(observation.mysql(), runId, expectedId);
        if (mysql != null) {
            return mysql;
        }
        String doris = doris(observation);
        if (doris != null) {
            return doris;
        }
        if (observation.committedOffsets() != 0) {
            return "offset-committed";
        }
        return "";
    }

    private static String phase(
            List<ResultView> results, String expectedId, OdsIngestionResult.Kind kind, boolean dorisCalled) {
        if (results == null || results.isEmpty()) {
            return "not-consumed";
        }
        if (unexpected(results, expectedId)) {
            return "unexpected-message";
        }
        if (results.size() != 1 || results.get(0).kind() != kind || results.get(0).dorisCalled() != dorisCalled
                || !expectedId.equals(results.get(0).ingestionId())) {
            return "mismatch";
        }
        return null;
    }

    private static boolean unexpected(List<ResultView> results, String expectedId) {
        if (results == null) {
            return false;
        }
        for (ResultView result : results) {
            if (result == null || !expectedId.equals(result.ingestionId())) {
                return true;
            }
        }
        return false;
    }

    private static String mysql(MysqlView mysql, String runId, String expectedId) {
        if (mysql == null || mysql.failed()) {
            return "mysql-failed";
        }
        if (!mysql.present() || mysql.count() != 1) {
            return "mysql-count";
        }
        String marker = marker(runId);
        byte[] body = marker.getBytes(StandardCharsets.UTF_8);
        if (!expectedId.equals(mysql.ingestionId())
                || !SOURCE_SYSTEM.equals(mysql.sourceSystem())
                || !messageId(runId).equals(mysql.sourceMessageId())
                || !EVENT_ID.equals(mysql.sourceEventId())
                || !STORE_ID.equals(mysql.storeId())
                || !MESSAGE_TYPE.equals(mysql.messageType())
                || !PAYLOAD_FORMAT.equals(mysql.payloadFormat())
                || !marker.equals(mysql.payloadText())
                || mysql.payloadByteLength() != body.length
                || !sha256(body).equals(mysql.payloadSha256())
                || !("ods-raw:" + expectedId).equals(mysql.rawPayloadReference())
                || mysql.status() != OdsIngestionStatus.INDEXED) {
            return "mysql-body";
        }
        return null;
    }

    private static String doris(Observation observation) {
        return switch (observation.dorisState()) {
            case PERMISSION_DENIED -> "doris-permission";
            case EMPTY -> "doris-empty";
            case DUPLICATE -> "doris-duplicate";
            case FAILED -> "doris-failed";
            case ONE -> matchesIndex(observation) ? null : "doris-mismatch";
        };
    }

    private static boolean matchesIndex(Observation observation) {
        MysqlView mysql = observation.mysql();
        IndexView index = observation.dorisRow();
        if (mysql == null || index == null) {
            return false;
        }
        return mysql.ingestionId().equals(index.ingestionId())
                && mysql.sourceSystem().equals(index.sourceSystem())
                && mysql.sourceMessageId().equals(index.sourceMessageId())
                && mysql.sourceEventId().equals(index.sourceEventId())
                && mysql.storeId().equals(index.storeId())
                && mysql.messageType().equals(index.messageType())
                && mysql.receivedAtEpochMilli() == index.receivedAtEpochMilli()
                && mysql.payloadFormat().equals(index.payloadFormat())
                && mysql.payloadByteLength() == index.payloadByteLength()
                && mysql.payloadSha256().equals(index.payloadSha256())
                && mysql.rawPayloadReference().equals(index.rawPayloadReference())
                && mysql.status().name().equals(index.ingestionStatus());
    }

    private static String requireRunId(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches()) {
            throw new IllegalArgumentException("验收运行号无效");
        }
        return runId;
    }

    private static String sha256(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance(DIGEST_ALGORITHM).digest(value);
            StringBuilder text = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                text.append(Character.forDigit((item >> 4) & 0xf, 16));
                text.append(Character.forDigit(item & 0xf, 16));
            }
            return text.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    enum DorisState {
        ONE,
        EMPTY,
        DUPLICATE,
        PERMISSION_DENIED,
        FAILED
    }

    record ResultView(OdsIngestionResult.Kind kind, String ingestionId, boolean dorisCalled) {
    }

    record MysqlView(
            boolean failed,
            boolean present,
            int count,
            String ingestionId,
            String sourceSystem,
            String sourceMessageId,
            String sourceEventId,
            String storeId,
            String messageType,
            long receivedAtEpochMilli,
            String payloadFormat,
            String payloadText,
            int payloadByteLength,
            String payloadSha256,
            String rawPayloadReference,
            OdsIngestionStatus status) {
    }

    record IndexView(
            String ingestionId,
            String sourceSystem,
            String sourceMessageId,
            String sourceEventId,
            String storeId,
            String messageType,
            long receivedAtEpochMilli,
            String payloadFormat,
            int payloadByteLength,
            String payloadSha256,
            String rawPayloadReference,
            String ingestionStatus) {
    }

    record Observation(
            String runId,
            boolean produced,
            List<ResultView> initial,
            List<ResultView> conflict,
            List<ResultView> replay,
            MysqlView mysql,
            DorisState dorisState,
            IndexView dorisRow,
            long committedOffsets) {
    }
}
