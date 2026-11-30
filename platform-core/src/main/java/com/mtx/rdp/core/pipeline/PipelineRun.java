package com.mtx.rdp.core.pipeline;

/**
 * 单次编排入口。调用方不依赖具体阶段实现。
 */
public interface PipelineRun {

    PipelineExecutionResult execute(PipelineInput input);
}
