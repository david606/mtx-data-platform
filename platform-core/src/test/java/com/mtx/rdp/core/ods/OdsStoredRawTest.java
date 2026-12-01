package com.mtx.rdp.core.ods;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class OdsStoredRawTest {

    @Test
    void payloadCopiesStayIndependent() {
        byte[] original = new byte[] {1, 2, 3};
        OdsStoredRaw stored = stored(original);

        original[0] = 9;
        byte[] firstRead = stored.payload();
        firstRead[0] = 7;
        byte[] secondRead = stored.payload();

        assertNotSame(firstRead, secondRead);
        assertArrayEquals(new byte[] {1, 2, 3}, secondRead);
        assertEquals(3, stored.payloadByteLength());
    }

    @Test
    void terminalStatusesDoNotMoveAndFailedCanLeave() {
        assertFalse(OdsIngestionStatus.BODY_STORED.allowsTransitionTo(OdsIngestionStatus.BODY_STORED));
        assertTrue(OdsIngestionStatus.BODY_STORED.allowsTransitionTo(OdsIngestionStatus.INDEXED));
        assertTrue(OdsIngestionStatus.BODY_STORED.allowsTransitionTo(OdsIngestionStatus.INDEX_FAILED));
        assertTrue(OdsIngestionStatus.BODY_STORED.allowsTransitionTo(OdsIngestionStatus.INDEX_UNKNOWN));
        assertFalse(OdsIngestionStatus.INDEX_FAILED.allowsTransitionTo(OdsIngestionStatus.INDEX_FAILED));
        assertTrue(OdsIngestionStatus.INDEX_FAILED.allowsTransitionTo(OdsIngestionStatus.INDEXED));
        assertTrue(OdsIngestionStatus.INDEX_FAILED.allowsTransitionTo(OdsIngestionStatus.INDEX_UNKNOWN));
        assertFalse(OdsIngestionStatus.INDEXED.allowsTransitionTo(OdsIngestionStatus.BODY_STORED));
        assertFalse(OdsIngestionStatus.INDEXED.allowsTransitionTo(OdsIngestionStatus.INDEX_FAILED));
        assertFalse(OdsIngestionStatus.INDEXED.allowsTransitionTo(OdsIngestionStatus.INDEX_UNKNOWN));
        assertFalse(OdsIngestionStatus.INDEX_UNKNOWN.allowsTransitionTo(OdsIngestionStatus.INDEX_FAILED));
        assertFalse(OdsIngestionStatus.INDEX_UNKNOWN.allowsTransitionTo(OdsIngestionStatus.INDEXED));
        assertFalse(OdsIngestionStatus.INDEX_UNKNOWN.allowsTransitionTo(OdsIngestionStatus.BODY_STORED));
    }

    private static OdsStoredRaw stored(byte[] payload) {
        return new OdsStoredRaw(
                OdsIngestionId.fromSource("pos", "msg-1"),
                "pos",
                "msg-1",
                "evt-1",
                "store-1",
                "order.created",
                Instant.parse("2026-12-01T02:03:04.005Z"),
                OdsRawMessage.FORMAT_UTF8,
                payload.length,
                "digest",
                payload,
                "ods-raw:" + OdsIngestionId.fromSource("pos", "msg-1"),
                OdsIngestionStatus.BODY_STORED);
    }
}
