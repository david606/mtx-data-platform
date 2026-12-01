package com.mtx.rdp.core.ods;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一条待保存的 ODS 原始消息。
 * <pre>
 * 1. 正文只保留调用方字节副本。本阶段只接受标明为 utf-8 的正文。
 * 2. 长度和 SHA-256 在对象形成时计算。摘要失败则不形成消息。
 * 3. ingestion_id 来自来源系统与来源消息号，不来自执行 UUID。
 * 4. raw_payload_reference 指向这份正文，不包含正文本身。
 * </pre>
 */
public final class OdsRawMessage {

    public static final String FORMAT_UTF8 = "utf-8";

    public static final int MAX_PAYLOAD_BYTES = 1_048_576;

    private static final int MAX_SYSTEM = 64;

    private static final int MAX_MESSAGE_ID = 128;

    private static final int MAX_EVENT_ID = 128;

    private static final int MAX_STORE = 64;

    private static final int MAX_TYPE = 64;

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

    private static final String DIGEST_ALGORITHM = "SHA-256";

    private static final String REFERENCE_PREFIX = "ods-raw:";

    private final String sourceSystem;

    private final String sourceMessageId;

    private final String sourceEventId;

    private final String storeId;

    private final String messageType;

    private final Instant receivedAt;

    private final String payloadFormat;

    private final byte[] payload;

    private final String payloadSha256;

    private final String ingestionId;

    public OdsRawMessage(
            String sourceSystem,
            String sourceMessageId,
            String sourceEventId,
            String storeId,
            String messageType,
            Instant receivedAt,
            String payloadFormat,
            byte[] payload) {
        this.sourceSystem = requireToken(sourceSystem, MAX_SYSTEM, "来源系统无效");
        this.sourceMessageId = requireToken(sourceMessageId, MAX_MESSAGE_ID, "来源消息号无效");
        this.sourceEventId = requireToken(sourceEventId, MAX_EVENT_ID, "来源事件号无效");
        this.storeId = requireToken(storeId, MAX_STORE, "门店标识无效");
        this.messageType = requireToken(messageType, MAX_TYPE, "消息类型无效");
        if (receivedAt == null) {
            throw new IllegalArgumentException("接收时间不能为空");
        }
        if (!FORMAT_UTF8.equals(payloadFormat)) {
            throw new IllegalArgumentException("本阶段只接受 utf-8 原文");
        }
        if (payload == null || payload.length < 1 || payload.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("原文长度无效");
        }
        this.receivedAt = receivedAt;
        this.payloadFormat = payloadFormat;
        this.payload = payload.clone();
        this.payloadSha256 = hex(digest(this.payload));
        this.ingestionId = OdsIngestionId.fromSource(this.sourceSystem, this.sourceMessageId);
    }

    public String sourceSystem() {
        return sourceSystem;
    }

    public String sourceMessageId() {
        return sourceMessageId;
    }

    public String sourceEventId() {
        return sourceEventId;
    }

    public String storeId() {
        return storeId;
    }

    public String messageType() {
        return messageType;
    }

    public Instant receivedAt() {
        return receivedAt;
    }

    public String payloadFormat() {
        return payloadFormat;
    }

    public byte[] payload() {
        return payload.clone();
    }

    public int payloadByteLength() {
        return payload.length;
    }

    public String payloadSha256() {
        return payloadSha256;
    }

    public String ingestionId() {
        return ingestionId;
    }

    public String rawPayloadReference() {
        return REFERENCE_PREFIX + ingestionId;
    }

    private static String requireToken(String value, int max, String message) {
        if (value == null || value.length() > max || !TOKEN.matcher(value).matches()) {
            throw new IllegalArgumentException(message);
        }
        return value;
    }

    private static byte[] digest(byte[] value) {
        try {
            return MessageDigest.getInstance(DIGEST_ALGORITHM).digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private static String hex(byte[] value) {
        StringBuilder text = new StringBuilder(value.length * 2);
        for (byte item : value) {
            text.append(Character.forDigit((item >> 4) & 0xf, 16));
            text.append(Character.forDigit(item & 0xf, 16));
        }
        return text.toString();
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof OdsRawMessage message)) {
            return false;
        }
        return sourceSystem.equals(message.sourceSystem)
                && sourceMessageId.equals(message.sourceMessageId)
                && sourceEventId.equals(message.sourceEventId)
                && storeId.equals(message.storeId)
                && messageType.equals(message.messageType)
                && receivedAt.equals(message.receivedAt)
                && payloadFormat.equals(message.payloadFormat)
                && Arrays.equals(payload, message.payload);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sourceSystem, sourceMessageId, sourceEventId, storeId, messageType,
                receivedAt, payloadFormat, Arrays.hashCode(payload));
    }
}
