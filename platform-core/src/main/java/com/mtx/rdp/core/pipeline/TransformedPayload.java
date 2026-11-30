package com.mtx.rdp.core.pipeline;

/**
 * Transform 交给质量检查的结构化结果。
 * 只保留原文副本、来源和解析出的文本，不带标准化规则版本。
 */
public record TransformedPayload(byte[] rawPayload, String sourceName, String structuredText) {

    public TransformedPayload {
        rawPayload = PayloadBytes.copy(rawPayload);
        if (rawPayload == null || rawPayload.length == 0) {
            throw new IllegalArgumentException("转换报文不能为空");
        }
        if (sourceName == null || sourceName.isBlank()) {
            throw new IllegalArgumentException("转换来源不能为空");
        }
        if (structuredText == null || structuredText.isBlank()) {
            throw new IllegalArgumentException("结构化文本不能为空");
        }
    }

    @Override
    public byte[] rawPayload() {
        return PayloadBytes.copy(rawPayload);
    }
}
