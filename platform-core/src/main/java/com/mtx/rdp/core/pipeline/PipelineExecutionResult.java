package com.mtx.rdp.core.pipeline;

/**
 * 单次编排的统一结果。
 * <pre>
 * 1. 输入被拒绝时没有执行标识。
 * 2. 进入阶段之后，成功和失败都带上本次执行标识。
 * 3. 失败说明不能为空，结果本身也不用 null 表示失败。
 * </pre>
 */
public record PipelineExecutionResult(PipelineOutcome outcome, String detail, String executionId) {

    public PipelineExecutionResult {
        if (outcome == null) {
            throw new IllegalArgumentException("编排结果类别不能为空");
        }
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("编排结果说明不能为空");
        }
        if (outcome == PipelineOutcome.INPUT_REJECTED) {
            executionId = null;
        } else if (executionId == null || executionId.isBlank()) {
            throw new IllegalArgumentException("阶段结果必须带有执行标识");
        }
    }

    public static PipelineExecutionResult inputRejected(String detail) {
        return new PipelineExecutionResult(PipelineOutcome.INPUT_REJECTED, detail, null);
    }
}
