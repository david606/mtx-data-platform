package com.mtx.rdp.core.pipeline;

import java.util.UUID;

/**
 * 一次执行的上下文。
 * 只保存本次标识，不保留上一轮报文或阶段结果。
 */
public final class PipelineExecutionContext {

    private final String executionId;

    private PipelineExecutionContext(String executionId) {
        this.executionId = executionId;
    }

    public static PipelineExecutionContext create() {
        return new PipelineExecutionContext(UUID.randomUUID().toString());
    }

    public String executionId() {
        return executionId;
    }
}
