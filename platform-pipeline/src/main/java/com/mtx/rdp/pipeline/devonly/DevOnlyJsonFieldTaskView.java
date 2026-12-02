package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.Presence;
import java.util.Optional;

/**
 * 一次 DEV_ONLY JSON 字段任务的查询结果。不是管理后台模型，也没有持久化。
 */
public record DevOnlyJsonFieldTaskView(
        String taskId,
        ExecTaskStatus status,
        Optional<String> extractionStatus,
        Optional<Presence> presence,
        Optional<FieldExecutionStatus> fieldExecutionStatus,
        Optional<String> observationResult,
        Optional<String> normalizationResult,
        Optional<String> rejectionReason,
        Optional<String> failureReason,
        boolean devOnlyPassthroughValue,
        String snapshotId,
        String snapshotRevision) {

    public DevOnlyJsonFieldTaskView {
        if (taskId == null || taskId.isBlank() || status == null) {
            throw new IllegalArgumentException("任务查询结果不完整");
        }
        if (snapshotId == null || snapshotId.isBlank() || snapshotRevision == null || snapshotRevision.isBlank()) {
            throw new IllegalArgumentException("任务查询结果缺少已固定快照版本");
        }
        extractionStatus = extractionStatus == null ? Optional.empty() : extractionStatus;
        presence = presence == null ? Optional.empty() : presence;
        fieldExecutionStatus = fieldExecutionStatus == null ? Optional.empty() : fieldExecutionStatus;
        observationResult = observationResult == null ? Optional.empty() : observationResult;
        normalizationResult = normalizationResult == null ? Optional.empty() : normalizationResult;
        rejectionReason = rejectionReason == null ? Optional.empty() : rejectionReason;
        failureReason = failureReason == null ? Optional.empty() : failureReason;
    }
}
