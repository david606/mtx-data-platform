package com.mtx.rdp.writer.doris;

import com.mtx.rdp.core.ods.OdsIngestionId;
import com.mtx.rdp.core.ods.OdsRawMessage;
import com.mtx.rdp.core.ods.OdsStoredRaw;

import java.time.Instant;
import java.util.regex.Pattern;

/**
 * 一条 Doris ODS 索引。只包含关联字段，不包含原始正文。
 */
public record DorisOdsIndexRecord(
        String ingestionId,
        String sourceSystem,
        String sourceMessageId,
        String sourceEventId,
        String storeId,
        String messageType,
        Instant receivedAt,
        String payloadFormat,
        long payloadByteLength,
        String payloadSha256,
        String rawPayloadReference,
        String ingestionStatus) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private static final Pattern REFERENCE = Pattern.compile("ods-raw:ods-[0-9a-f]{64}");

    public DorisOdsIndexRecord {
        if (!OdsIngestionId.matches(ingestionId)) {
            throw new IllegalArgumentException("摄取身份无效");
        }
        if (receivedAt == null) {
            throw new IllegalArgumentException("接收时间不能为空");
        }
        if (payloadByteLength < 1) {
            throw new IllegalArgumentException("原文长度无效");
        }
        if (payloadSha256 == null || !SHA256.matcher(payloadSha256).matches()) {
            throw new IllegalArgumentException("原文摘要无效");
        }
        if (rawPayloadReference == null || !REFERENCE.matcher(rawPayloadReference).matches()) {
            throw new IllegalArgumentException("原文引用无效");
        }
        if (ingestionStatus == null || ingestionStatus.isBlank()) {
            throw new IllegalArgumentException("索引状态不能为空");
        }
    }

    public static DorisOdsIndexRecord fromMessage(OdsRawMessage message, String ingestionStatus) {
        if (message == null) {
            throw new IllegalArgumentException("原文消息不能为空");
        }

        return new DorisOdsIndexRecord(
                message.ingestionId(),
                message.sourceSystem(),
                message.sourceMessageId(),
                message.sourceEventId(),
                message.storeId(),
                message.messageType(),
                message.receivedAt(),
                message.payloadFormat(),
                message.payloadByteLength(),
                message.payloadSha256(),
                message.rawPayloadReference(),
                ingestionStatus);
    }

    /**
     * 重复消息的索引只使用已经提交的原文行，不采用本次消息里的门店、事件号或接收时间。
     */
    public static DorisOdsIndexRecord fromStored(OdsStoredRaw stored, String ingestionStatus) {
        if (stored == null) {
            throw new IllegalArgumentException("已保存原文不能为空");
        }

        return new DorisOdsIndexRecord(
                stored.ingestionId(),
                stored.sourceSystem(),
                stored.sourceMessageId(),
                stored.sourceEventId(),
                stored.storeId(),
                stored.messageType(),
                stored.receivedAt(),
                stored.payloadFormat(),
                stored.payloadByteLength(),
                stored.payloadSha256(),
                stored.rawPayloadReference(),
                ingestionStatus);
    }
}
