package com.mtx.rdp.connector.memory;

import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.ConnectorStage;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineInput;

/**
 * 内存接入。
 * <pre>
 * 1. 只复制原始字节和来源名称。
 * 2. 不连接业务平台，也不解析金额。
 * 3. 输入不完整时返回失败，不返回空结果。
 * </pre>
 */
public final class InMemoryMessageConnector implements ConnectorStage {

    @Override
    public ConnectorResult receive(PipelineExecutionContext context, PipelineInput input) {
        if (context == null || input == null || input.sourceName() == null || input.sourceName().isBlank()) {
            return ConnectorResult.failed("接入输入不完整");
        }
        byte[] rawPayload = input.rawPayload();
        if (rawPayload == null || rawPayload.length == 0) {
            return ConnectorResult.failed("接入输入不完整");
        }
        return ConnectorResult.accepted(new IngestedPayload(rawPayload, input.sourceName()));
    }
}
