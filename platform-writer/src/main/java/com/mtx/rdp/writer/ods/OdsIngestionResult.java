package com.mtx.rdp.writer.ods;

/**
 * 一条 ODS 摄取的处理结果。
 * <pre>
 * 1. 执行 UUID 不出现在身份里。
 * 2. REPLAY_BLOCKED 和 INDEX_UNKNOWN 都表示不得换新身份再写 Doris。
 * 3. INDEX_FAILED 保留 MySQL 正文，恢复时仍使用原来的 ingestion_id。
 * </pre>
 */
public record OdsIngestionResult(Kind kind, String ingestionId, String detail, boolean dorisCalled) {

    public enum Kind {
        INDEXED,
        ALREADY_INDEXED,
        REPLAY_BLOCKED,
        CONFLICT,
        REJECTED,
        MYSQL_FAILED,
        MYSQL_UNKNOWN,
        INDEX_FAILED,
        INDEX_UNKNOWN,
        STATUS_UNKNOWN
    }

    public OdsIngestionResult {
        if (kind == null || detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("摄取结果不完整");
        }
        if (ingestionId == null) {
            ingestionId = "";
        }
    }

    public static OdsIngestionResult rejected(String detail) {
        return new OdsIngestionResult(Kind.REJECTED, "", detail, false);
    }
}
