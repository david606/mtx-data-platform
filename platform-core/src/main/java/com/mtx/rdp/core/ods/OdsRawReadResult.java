package com.mtx.rdp.core.ods;

/**
 * 按 ingestion_id 读取 ODS 原文和索引关联字段。
 */
public sealed interface OdsRawReadResult
        permits OdsRawReadResult.Found, OdsRawReadResult.Absent, OdsRawReadResult.Failed {

    record Found(OdsStoredRaw stored) implements OdsRawReadResult {

        public Found {
            if (stored == null) {
                throw new IllegalArgumentException("已保存原文不能为空");
            }
        }
    }

    record Absent(String ingestionId) implements OdsRawReadResult {

        public Absent {
            if (!OdsIngestionId.matches(ingestionId)) {
                throw new IllegalArgumentException("摄取身份无效");
            }
        }
    }

    record Failed(String detail) implements OdsRawReadResult {

        public Failed {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("读取失败说明不能为空");
            }
        }
    }
}
