package com.mtx.rdp.core.pipeline;

/**
 * 单次内存编排的结果类别。
 * 任一阶段失败后不再进入后续阶段。
 */
public enum PipelineOutcome {

    INPUT_REJECTED,

    CONNECTOR_FAILED,

    TRANSFORM_FAILED,

    QUALITY_REJECTED,

    QUALITY_FAILED,

    WRITER_FAILED,

    SUCCEEDED
}
