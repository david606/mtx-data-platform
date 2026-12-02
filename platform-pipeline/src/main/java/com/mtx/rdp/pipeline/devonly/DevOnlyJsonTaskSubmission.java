package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;

/**
 * DEV_ONLY JSON 字段任务的提交内容。
 * <pre>
 * 1. 只选择 snapshotId。字段映射和内部契约版本来自该任务随后固定的快照副本。
 * 2. rawPayload 是原始报文字节。提交时不解析，也不登记。
 * 3. 本类型不是生产任务。
 * </pre>
 */
public record DevOnlyJsonTaskSubmission(
        boolean devOnly,
        byte[] rawPayload,
        RawPayloadRef rawPayloadRef,
        String snapshotId,
        String fieldPath,
        String taskId,
        Instant observedAt) {

    public DevOnlyJsonTaskSubmission {
        if (rawPayload != null) {
            rawPayload = rawPayload.clone();
        }
        if (rawPayloadRef == null) {
            throw new IllegalArgumentException("DEV_ONLY 任务缺少原文引用");
        }
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 任务缺少 snapshotId");
        }
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 任务缺少 fieldPath");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 任务缺少 taskId");
        }
        if (observedAt == null) {
            throw new IllegalArgumentException("DEV_ONLY 任务缺少 observedAt");
        }
    }

    /**
     * 返回报文字节的副本。
     */
    @Override
    public byte[] rawPayload() {
        return rawPayload == null ? null : rawPayload.clone();
    }
}
