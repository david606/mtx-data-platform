package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.pipeline.PipelineOutcome;

/**
 * 一次显式执行的结果。未知提交不是成功或失败终态。
 * {@code anotherClaimPermitted} 只表示可以领取另一条任务。它不表示可以重试刚才那条。
 */
public record DevOnlyExecRunResult(
        Kind kind,
        String detail,
        PipelineOutcome pipelineOutcome,
        boolean pipelineInvoked,
        boolean anotherClaimPermitted) {

    public enum Kind {
        LAUNCH_REJECTED,
        STOPPED,
        IDLE,
        CLAIM_COMMIT_UNKNOWN,
        CLAIM_FAILED,
        READ_FAILED,
        DIGEST_FAILED,
        PIPELINE_SUCCEEDED,
        PIPELINE_FAILED,
        COMPLETE_COMMIT_UNKNOWN
    }

    public DevOnlyExecRunResult {
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("执行结果说明不能为空");
        }
        if (pipelineInvoked && pipelineOutcome == null && kind != Kind.COMPLETE_COMMIT_UNKNOWN) {
            throw new IllegalArgumentException("已调用 Pipeline 时必须保留实际结果");
        }
    }
}
