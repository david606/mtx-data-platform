package com.mtx.rdp.writer.devonly.json;

import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;

/**
 * DEV_ONLY JSON 任务提交草稿。字段与 pipeline {@code DevOnlyJsonTaskSubmission} 对齐。
 */
public record DevOnlyJsonTaskSubmitDraft(
        boolean devOnly,
        byte[] rawPayload,
        RawPayloadRef rawPayloadRef,
        String snapshotId,
        String fieldPath,
        String taskId,
        Instant observedAt) {

    public DevOnlyJsonTaskSubmitDraft {
        if (rawPayload != null) {
            rawPayload = rawPayload.clone();
        }
        if (rawPayloadRef == null) {
            throw new IllegalArgumentException("DEV_ONLY 任务草稿缺少原文引用");
        }
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 任务草稿缺少 snapshotId");
        }
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 任务草稿缺少 fieldPath");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 任务草稿缺少 taskId");
        }
        if (observedAt == null) {
            throw new IllegalArgumentException("DEV_ONLY 任务草稿缺少 observedAt");
        }
    }

    @Override
    public byte[] rawPayload() {
        return rawPayload == null ? null : rawPayload.clone();
    }

    @Override
    public String toString() {
        return "DevOnlyJsonTaskSubmitDraft[taskId=" + taskId
                + ", snapshotId=" + snapshotId
                + ", fieldPath=" + fieldPath
                + ", rawPayloadBytes=" + (rawPayload == null ? 0 : rawPayload.length)
                + "]";
    }
}