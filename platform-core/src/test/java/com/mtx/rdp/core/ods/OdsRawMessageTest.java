package com.mtx.rdp.core.ods;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class OdsRawMessageTest {

    @Test
    void identityComesFromSourceMessageAndKeepsUtf8Bytes() throws Exception {
        byte[] payload = "甲\n\"é".getBytes(StandardCharsets.UTF_8);
        Instant receivedAt = Instant.parse("2026-12-01T02:03:04.005Z");
        OdsRawMessage message = message(payload, "evt-1");
        OdsRawMessage sameMessageOtherEvent = message(payload, "evt-2");

        assertEquals(OdsIngestionId.fromSource("pos", "msg-1"), message.ingestionId());
        assertEquals(message.ingestionId(), sameMessageOtherEvent.ingestionId());
        assertFalse(message.ingestionId().equals(UUID.randomUUID().toString()));
        assertEquals(payload.length, message.payloadByteLength());
        assertArrayEquals(payload, message.payload());
        assertEquals(hex(MessageDigest.getInstance("SHA-256").digest(payload)), message.payloadSha256());
        assertEquals("ods-raw:" + message.ingestionId(), message.rawPayloadReference());
        assertEquals(receivedAt, message.receivedAt());
    }

    @Test
    void rejectsEmptyPayloadAndNonUtf8Format() {
        assertThrows(IllegalArgumentException.class, () -> message(new byte[0], "evt-1"));
        assertThrows(IllegalArgumentException.class, () -> new OdsRawMessage(
                "pos", "msg-1", "evt-1", "store-1", "order.created",
                Instant.parse("2026-12-01T02:03:04.005Z"), "gbk", new byte[] {1}));
    }

    private static OdsRawMessage message(byte[] payload, String eventId) {
        return new OdsRawMessage(
                "pos", "msg-1", eventId, "store-1", "order.created",
                Instant.parse("2026-12-01T02:03:04.005Z"), OdsRawMessage.FORMAT_UTF8, payload);
    }

    private static String hex(byte[] digest) {
        StringBuilder text = new StringBuilder();
        for (byte item : digest) {
            text.append(Character.forDigit((item >> 4) & 0xf, 16));
            text.append(Character.forDigit(item & 0xf, 16));
        }
        return text.toString();
    }
}
