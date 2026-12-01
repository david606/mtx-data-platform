package com.mtx.rdp.core.ods;

import java.time.Instant;
import java.util.Arrays;

/**
 * 已经从 ODS 原文库读出的一行。正文仍在 MySQL，不进入 Doris。
 */
public record OdsStoredRaw(
        String ingestionId,
        String sourceSystem,
        String sourceMessageId,
        String sourceEventId,
        String storeId,
        String messageType,
        Instant receivedAt,
        String payloadFormat,
        int payloadByteLength,
        String payloadSha256,
        byte[] payload,
        String rawPayloadReference,
        OdsIngestionStatus status) {

    public OdsStoredRaw {
        if (!OdsIngestionId.matches(ingestionId)) {
            throw new IllegalArgumentException("摄取身份无效");
        }
        if (payload == null) {
            throw new IllegalArgumentException("原文不能为空");
        }
        if (payloadByteLength != payload.length) {
            throw new IllegalArgumentException("原文长度与正文不一致");
        }
        if (status == null) {
            throw new IllegalArgumentException("摄取状态不能为空");
        }
        payload = payload.clone();
    }

    /**
     * 每次返回独立副本。构造时已经复制过，调用方不能通过任一数组改写内部正文。
     */
    @Override
    public byte[] payload() {
        return payload.clone();
    }

    /**
     * 正文和索引元数据都与已保存行一致。接收时间只比较到毫秒，与 DATETIME(3) 相同。
     */
    public boolean sameBodyAndIndexMetadata(OdsRawMessage message) {
        if (message == null) {
            return false;
        }
        return sourceSystem.equals(message.sourceSystem())
                && sourceMessageId.equals(message.sourceMessageId())
                && sourceEventId.equals(message.sourceEventId())
                && storeId.equals(message.storeId())
                && messageType.equals(message.messageType())
                && payloadFormat.equals(message.payloadFormat())
                && receivedAt.toEpochMilli() == message.receivedAt().toEpochMilli()
                && payloadSha256.equals(message.payloadSha256())
                && Arrays.equals(payload, message.payload());
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof OdsStoredRaw stored)) {
            return false;
        }
        return ingestionId.equals(stored.ingestionId)
                && sourceSystem.equals(stored.sourceSystem)
                && sourceMessageId.equals(stored.sourceMessageId)
                && sourceEventId.equals(stored.sourceEventId)
                && storeId.equals(stored.storeId)
                && messageType.equals(stored.messageType)
                && receivedAt.equals(stored.receivedAt)
                && payloadFormat.equals(stored.payloadFormat)
                && payloadByteLength == stored.payloadByteLength
                && payloadSha256.equals(stored.payloadSha256)
                && rawPayloadReference.equals(stored.rawPayloadReference)
                && status == stored.status
                && Arrays.equals(payload, stored.payload);
    }

    @Override
    public int hashCode() {
        return ingestionId.hashCode();
    }
}
