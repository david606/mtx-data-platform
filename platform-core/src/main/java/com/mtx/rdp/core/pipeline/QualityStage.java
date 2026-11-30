package com.mtx.rdp.core.pipeline;

/**
 * 质量阶段。只判断当前结构是否完整，不调用写入。
 */
public interface QualityStage {

    QualityResult check(PipelineExecutionContext context, TransformedPayload transformed);
}
