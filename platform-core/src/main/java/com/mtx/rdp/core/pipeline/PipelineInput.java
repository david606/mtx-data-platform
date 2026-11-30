package com.mtx.rdp.core.pipeline;

/**
 * 单次编排的原始输入。
 * 构造和读取都会复制字节，调用方改原数组不影响这次执行。
 */
public record PipelineInput(byte[] rawPayload, String sourceName) {

    public PipelineInput {
        rawPayload = PayloadBytes.copy(rawPayload);
    }

    @Override
    public byte[] rawPayload() {
        return PayloadBytes.copy(rawPayload);
    }
}
