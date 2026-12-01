package com.mtx.rdp.pipeline;

import com.mtx.rdp.core.pipeline.PipelineOutcome;

/**
 * 契约快照单次内存编排的结果。
 * <pre>
 * 1. SUCCEEDED 对应该链路的成功，不表示数据库或 Doris 已经写入。
 * 2. 契约未唯一解析时没有内部契约版本，后续阶段也没有执行。
 * 3. 解析成功后的失败仍保留本次快照和内部契约版本。
 * </pre>
 */
public record ContractMemoryResult(
        PipelineOutcome outcome,
        String detail,
        String executionId,
        String snapshotId,
        String contractVersionId) {

    public ContractMemoryResult {
        if (outcome == null) {
            throw new IllegalArgumentException("编排结果类别不能为空");
        }
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("编排结果说明不能为空");
        }
        if (outcome == PipelineOutcome.INPUT_REJECTED) {
            if (executionId != null || snapshotId != null || contractVersionId != null) {
                throw new IllegalArgumentException("输入被拒绝时不能带有执行标识或契约版本");
            }
        } else if (executionId == null || executionId.isBlank() || snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("阶段结果必须带有执行标识和已固定快照");
        }
        if (outcome == PipelineOutcome.CONTRACT_VERSION_UNRESOLVED && contractVersionId != null) {
            throw new IllegalArgumentException("未唯一解析时不能带有内部契约版本");
        }
        if (resolved(outcome) && (contractVersionId == null || contractVersionId.isBlank())) {
            throw new IllegalArgumentException("已解析阶段必须带有内部契约版本");
        }
    }

    private static boolean resolved(PipelineOutcome outcome) {
        return outcome == PipelineOutcome.TRANSFORM_FAILED
                || outcome == PipelineOutcome.QUALITY_REJECTED
                || outcome == PipelineOutcome.QUALITY_FAILED
                || outcome == PipelineOutcome.QUALITY_INDETERMINATE
                || outcome == PipelineOutcome.WRITER_FAILED
                || outcome == PipelineOutcome.SUCCEEDED;
    }
}
