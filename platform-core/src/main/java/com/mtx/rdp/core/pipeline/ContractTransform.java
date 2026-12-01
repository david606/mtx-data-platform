package com.mtx.rdp.core.pipeline;

/**
 * 使用已解析内部契约版本的转换。
 * 实现不由 Pipeline 选择，调用方在装配时传入。
 */
public interface ContractTransform {

    TransformResult transform(PipelineExecutionContext context, ContractTransformInput input);
}
