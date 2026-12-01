package com.mtx.rdp.worker.ods;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.rdp.core.ods.OdsRawMessage;

import java.time.Instant;

/**
 * 第一条 ODS 链路使用的 Kafka 正文。
 * <pre>
 * 1. 这是本阶段的摄取信封，不是已经批准的外部契约。
 * 2. 持久化的正文是 payloadText 的 UTF-8 字节，不是整段信封。
 * 3. 不从 Kafka Key 或 Header 推导业务身份。
 * </pre>
 */
public final class OdsKafkaMessage {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OdsKafkaMessage() {
    }

    public static OdsRawMessage parse(byte[] value) {
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException("Kafka 消息没有正文");
        }
        JsonNode node;
        try {
            node = MAPPER.readTree(value);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Kafka 消息不是 JSON 对象");
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Kafka 消息不是 JSON 对象");
        }
        String payloadText = text(node, "payloadText");
        return new OdsRawMessage(
                text(node, "sourceSystem"),
                text(node, "sourceMessageId"),
                text(node, "sourceEventId"),
                text(node, "storeId"),
                text(node, "messageType"),
                instant(node),
                text(node, "payloadFormat"),
                payloadText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) {
            throw new IllegalArgumentException("Kafka 消息缺少 " + field);
        }
        return value.asText();
    }

    private static Instant instant(JsonNode node) {
        try {
            return Instant.parse(text(node, "receivedAt"));
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("Kafka 消息的接收时间无效");
        }
    }
}
