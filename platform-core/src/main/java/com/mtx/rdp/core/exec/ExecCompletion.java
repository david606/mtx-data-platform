package com.mtx.rdp.core.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

/**
 * 同一次完成事务要写入的终态。
 * 成功必须带实际成功结果。失败可以没有 Pipeline 结果，但不能伪造成功结果。
 */
public record ExecCompletion(
        RawPayloadRef taskId,
        String workerId,
        ExecTaskStatus status,
        String failureCategory,
        String failureDetail,
        String pipelineOutcome,
        Integer payloadLength,
        byte[] payloadSha256,
        Instant finishedAt) {

    public static final int SHA256_LENGTH = 32;

    public static final int FAILURE_DETAIL_MAX_CODE_POINTS = 500;

    public ExecCompletion {
        if (taskId == null || workerId == null || workerId.isEmpty() || finishedAt == null) {
            throw new IllegalArgumentException("完成参数不完整");
        }
        if (status != ExecTaskStatus.SUCCEEDED && status != ExecTaskStatus.FAILED) {
            throw new IllegalArgumentException("完成状态只能是成功或失败");
        }
        if (!ExecTaskStatus.RUNNING.canMoveTo(status)) {
            throw new IllegalArgumentException("完成状态不能从运行中转入");
        }
        if (pipelineOutcome != null && !isActualOutcome(pipelineOutcome)) {
            throw new IllegalArgumentException("Pipeline 结果必须是实际枚举名");
        }
        if (status == ExecTaskStatus.SUCCEEDED) {
            if (failureCategory != null || failureDetail != null) {
                throw new IllegalArgumentException("成功完成不能带失败信息");
            }
            if (!PipelineOutcome.SUCCEEDED.name().equals(pipelineOutcome)) {
                throw new IllegalArgumentException("成功完成必须带实际成功结果");
            }
        } else if (failureCategory == null || failureCategory.isEmpty()) {
            throw new IllegalArgumentException("失败完成必须带失败分类");
        } else if (PipelineOutcome.SUCCEEDED.name().equals(pipelineOutcome)) {
            throw new IllegalArgumentException("失败完成不能写成功结果");
        } else if (pipelineOutcome != null && pipelineOutcome.isEmpty()) {
            throw new IllegalArgumentException("失败完成不能写空的 Pipeline 结果");
        }
        if (failureDetail != null
                && failureDetail.codePointCount(0, failureDetail.length()) > FAILURE_DETAIL_MAX_CODE_POINTS) {
            throw new IllegalArgumentException("失败说明超过 500 个字符");
        }
        if (payloadLength != null && payloadLength < 0) {
            throw new IllegalArgumentException("原文长度不能为负");
        }
        if (payloadSha256 != null) {
            payloadSha256 = payloadSha256.clone();
            if (payloadSha256.length != SHA256_LENGTH) {
                throw new IllegalArgumentException("SHA-256 必须是 32 字节");
            }
        }
    }

    @Override
    public byte[] payloadSha256() {
        return payloadSha256 == null ? null : payloadSha256.clone();
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ExecCompletion completion)) {
            return false;
        }
        return taskId.equals(completion.taskId)
                && workerId.equals(completion.workerId)
                && status == completion.status
                && Objects.equals(failureCategory, completion.failureCategory)
                && Objects.equals(failureDetail, completion.failureDetail)
                && Objects.equals(pipelineOutcome, completion.pipelineOutcome)
                && Objects.equals(payloadLength, completion.payloadLength)
                && Arrays.equals(payloadSha256, completion.payloadSha256)
                && finishedAt.equals(completion.finishedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(taskId, workerId, status, failureCategory, failureDetail,
                pipelineOutcome, payloadLength, Arrays.hashCode(payloadSha256), finishedAt);
    }

    private static boolean isActualOutcome(String name) {
        for (PipelineOutcome outcome : PipelineOutcome.values()) {
            if (outcome.name().equals(name)) {
                return true;
            }
        }
        return false;
    }
}
