package com.mtx.rdp.core.ods;

/**
 * MySQL 中一条 ODS 原文的恢复状态。
 * <pre>
 * 1. BODY_STORED 表示正文已提交，索引尚未确认。
 * 2. INDEXED 表示 Doris 明确成功，并且状态已经写回。
 * 3. INDEX_FAILED 表示 Doris 明确失败且没有加载行，允许用同一个摄取身份再写一次。
 * 4. INDEX_UNKNOWN 表示结果未知或部分成功。禁止换一个新身份重放。
 * 5. BODY_STORED 可以迁到 INDEXED、INDEX_FAILED 或 INDEX_UNKNOWN。
 * 6. INDEX_FAILED 可以迁到 INDEXED 或 INDEX_UNKNOWN。再次明确失败保持原状态，不是迁移。
 * 7. INDEXED 和 INDEX_UNKNOWN 不能再迁移。
 * </pre>
 */
public enum OdsIngestionStatus {

    BODY_STORED,
    INDEXED,
    INDEX_FAILED,
    INDEX_UNKNOWN;

    public boolean allowsTransitionTo(OdsIngestionStatus next) {
        if (next == null || next == this) {
            return false;
        }
        return switch (this) {
            case BODY_STORED -> next == INDEXED || next == INDEX_FAILED || next == INDEX_UNKNOWN;
            case INDEX_FAILED -> next == INDEXED || next == INDEX_UNKNOWN;
            case INDEXED, INDEX_UNKNOWN -> false;
        };
    }

    public static OdsIngestionStatus parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("摄取状态不能为空");
        }
        try {
            return OdsIngestionStatus.valueOf(text);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("摄取状态无效");
        }
    }
}
