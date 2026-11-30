package com.mtx.rdp.core.pipeline;

/**
 * 接入阶段。实现只处理本次上下文中的内存报文，不连接业务平台。
 */
public interface ConnectorStage {

    ConnectorResult receive(PipelineExecutionContext context, PipelineInput input);
}
