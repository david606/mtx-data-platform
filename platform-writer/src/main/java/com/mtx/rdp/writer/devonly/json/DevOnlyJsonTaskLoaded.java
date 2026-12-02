package com.mtx.rdp.writer.devonly.json;

import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;

/**
 * 从库中读出的任务与固定副本。不包含运行时快照注册表。
 */
public record DevOnlyJsonTaskLoaded(
        String taskId,
        boolean devOnly,
        RawPayloadRef rawPayloadRef,
        byte[] rawPayload,
        String fieldPath,
        Instant observedAt,
        ExecTaskStatus status,
        String workerId,
        Instant createdAt,
        Instant claimedAt,
        Instant finishedAt,
        DevOnlyJsonTaskSnapshotCopy snapshotCopy) {

    public DevOnlyJsonTaskLoaded {
        if (rawPayload != null) {
            rawPayload = rawPayload.clone();
        }
        if (snapshotCopy == null) {
            throw new IllegalArgumentException("任务读取结果缺少快照副本");
        }
    }

    @Override
    public byte[] rawPayload() {
        return rawPayload == null ? null : rawPayload.clone();
    }
}