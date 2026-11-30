package com.mtx.rdp.core.pipeline;

/**
 * Connector 交给后续阶段的接入结果。字节在进入和读出时各复制一次。
 */
public record IngestedPayload(byte[] rawPayload, String sourceName) {

    public IngestedPayload {
        rawPayload = PayloadBytes.copy(rawPayload);
        if (rawPayload == null || rawPayload.length == 0) {
            throw new IllegalArgumentException("接入报文不能为空");
        }
        if (sourceName == null || sourceName.isBlank()) {
            throw new IllegalArgumentException("接入来源不能为空");
        }
    }

    @Override
    public byte[] rawPayload() {
        return PayloadBytes.copy(rawPayload);
    }
}
