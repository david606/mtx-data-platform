package com.mtx.rdp.writer.devonly.json;

import com.mtx.rdp.core.exec.ExecTaskStatus;
import java.time.Instant;
import java.util.Optional;

/**
 * DEV_ONLY JSON 任务成功完成时的结果。确定性业务拒绝也走成功终态并带拒绝字段。
 */
public record DevOnlyJsonTaskCompletion(
        ExecTaskStatus status,
        Instant finishedAt,
        Optional<String> extractionStatus,
        Optional<String> rejectionReason,
        Optional<String> failureReason) {

    public DevOnlyJsonTaskCompletion {
        if (status != ExecTaskStatus.SUCCEEDED && status != ExecTaskStatus.FAILED) {
            throw new IllegalArgumentException("完成状态必须是 SUCCEEDED 或 FAILED");
        }
        if (finishedAt == null) {
            throw new IllegalArgumentException("完成时间不能为空");
        }
        extractionStatus = extractionStatus == null ? Optional.empty() : extractionStatus;
        rejectionReason = rejectionReason == null ? Optional.empty() : rejectionReason;
        failureReason = failureReason == null ? Optional.empty() : failureReason;
    }
}