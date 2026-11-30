package com.mtx.rdp.writer.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 一次只读看到的任务和尝试。没有尝试时尝试字段为空。
 */
public record DevOnlyExecSnapshot(
        RawPayloadRef taskId,
        String status,
        String workerId,
        String failureCategory,
        String failureDetail,
        String outcome,
        String attemptFailureCategory,
        String pipelineOutcome,
        Integer payloadLength,
        byte[] payloadSha256,
        boolean attemptPresent) {

    public DevOnlyExecSnapshot {
        if (taskId == null || status == null || status.isEmpty()) {
            throw new IllegalArgumentException("任务观察不完整");
        }
        if (payloadLength != null && payloadLength < 0) {
            throw new IllegalArgumentException("原文长度不能为负");
        }
        payloadSha256 = payloadSha256 == null ? null : payloadSha256.clone();
    }

    @Override
    public byte[] payloadSha256() {
        return payloadSha256 == null ? null : payloadSha256.clone();
    }
}
