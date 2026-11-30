package com.mtx.rdp.core.pipeline;

/**
 * 写入阶段。只接收质量通过的数据，并返回这次写入的结果。
 */
public interface WriterStage {

    WriteResult write(PipelineExecutionContext context, TransformedPayload accepted);
}
