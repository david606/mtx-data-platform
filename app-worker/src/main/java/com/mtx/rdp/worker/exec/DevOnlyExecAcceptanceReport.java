package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.pipeline.PipelineOutcome;

/**
 * 一次验收的停止点或观察结果。本结果不表示已经删除数据。
 */
public record DevOnlyExecAcceptanceReport(
        Stage stage,
        String detail,
        boolean pipelineInvoked,
        PipelineOutcome pipelineOutcome,
        boolean connectionReusable,
        String requestKey,
        String observedStatus,
        String observedFailureCategory,
        String observedPipelineOutcome,
        Integer observedLength,
        byte[] observedSha256) {

    public enum Stage {
        DISABLED,
        REJECTED,
        STOPPED,
        OBSERVED,
        VERIFIED
    }

    public DevOnlyExecAcceptanceReport {
        if (stage == null) {
            throw new IllegalArgumentException("验收阶段不能为空");
        }
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("验收说明不能为空");
        }
        if (observedLength != null && observedLength < 0) {
            throw new IllegalArgumentException("观察到的长度不能为负");
        }
        observedSha256 = observedSha256 == null ? null : observedSha256.clone();
    }

    public boolean dataDeleted() {
        return false;
    }

    @Override
    public byte[] observedSha256() {
        return observedSha256 == null ? null : observedSha256.clone();
    }

    public String toDisplayString() {
        return "stage=" + stage
                + "\ndetail=" + detail
                + "\nrequestKey=" + requestKey
                + "\npipelineInvoked=" + pipelineInvoked
                + "\npipelineOutcome=" + pipelineOutcome
                + "\nobservedStatus=" + observedStatus
                + "\nobservedFailureCategory=" + observedFailureCategory
                + "\nobservedPipelineOutcome=" + observedPipelineOutcome
                + "\nobservedLength=" + observedLength
                + "\nobservedSha256=" + hex(observedSha256)
                + "\ndataDeleted=" + dataDeleted()
                + "\nconnectionReusable=" + connectionReusable
                + "\n";
    }

    private static String hex(byte[] value) {
        if (value == null) {
            return "";
        }
        StringBuilder text = new StringBuilder(value.length * 2);
        for (byte item : value) {
            text.append(Character.forDigit((item >> 4) & 0xF, 16));
            text.append(Character.forDigit(item & 0xF, 16));
        }
        return text.toString();
    }
}
