package com.mtx.rdp.core.ods;

/**
 * 一次 ODS 原文插入的结果。
 * <pre>
 * 1. Inserted 表示本次新提交了一行，状态是 BODY_STORED。
 * 2. Existing 表示同一个来源消息已经存在且摘要一致，不覆盖正文。
 * 3. Conflict 表示来源消息已存在但正文摘要不同，不覆盖。
 * 4. DefiniteFailure 表示数据库明确拒绝，连接仍可继续使用。
 * 5. CommitUnknown 表示提交或回滚结果无法确认。调用方不得据此再写 Doris。
 * </pre>
 */
public sealed interface OdsRawSaveResult
        permits OdsRawSaveResult.Inserted, OdsRawSaveResult.Existing, OdsRawSaveResult.Conflict,
        OdsRawSaveResult.DefiniteFailure, OdsRawSaveResult.CommitUnknown {

    record Inserted(OdsStoredRaw stored) implements OdsRawSaveResult {

        public Inserted {
            if (stored == null) {
                throw new IllegalArgumentException("已保存原文不能为空");
            }
        }
    }

    record Existing(OdsStoredRaw stored) implements OdsRawSaveResult {

        public Existing {
            if (stored == null) {
                throw new IllegalArgumentException("已有原文不能为空");
            }
        }
    }

    record Conflict(String ingestionId, String detail) implements OdsRawSaveResult {

        public Conflict {
            if (!OdsIngestionId.matches(ingestionId) || detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("冲突结果不完整");
            }
        }
    }

    record DefiniteFailure(String detail) implements OdsRawSaveResult {

        public DefiniteFailure {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("失败说明不能为空");
            }
        }
    }

    record CommitUnknown(String detail) implements OdsRawSaveResult {

        public CommitUnknown {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("未知结果说明不能为空");
            }
        }
    }
}
