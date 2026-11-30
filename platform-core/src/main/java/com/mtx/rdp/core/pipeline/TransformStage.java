package com.mtx.rdp.core.pipeline;

/**
 * 转换阶段。把接入结果变成结构化文本，或明确返回解析失败。
 */
public interface TransformStage {

    TransformResult transform(PipelineExecutionContext context, IngestedPayload ingested);
}
