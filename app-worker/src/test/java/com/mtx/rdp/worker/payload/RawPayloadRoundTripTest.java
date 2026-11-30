package com.mtx.rdp.worker.payload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import com.mtx.rdp.core.payload.RawPayloadStore;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RawPayloadRoundTripTest {

    @Test
    void matchesUtf8MultibyteBinaryZeroAndRandomBytes() {
        for (byte[] payload : List.of(
                "{\"order\":1}".getBytes(StandardCharsets.UTF_8),
                "订单".getBytes(StandardCharsets.UTF_8),
                new byte[] {(byte) 0xff, (byte) 0xfe},
                new byte[] {1, 0, 2, 0},
                new byte[] {9, 8, 7, 6, 5})) {
            MemoryStore store = new MemoryStore();
            RawPayloadRoundTripResult.Matched matched = assertInstanceOf(
                    RawPayloadRoundTripResult.Matched.class, new RawPayloadRoundTrip().check(payload, store));
            assertArrayEquals(payload, store.rows.get(matched.reference()));
            assertEquals(1, store.saves);
            assertEquals(1, store.reads);
        }
    }

    @Test
    void emptyArrayRoundTripsAndNullDoesNotCallStore() {
        MemoryStore store = new MemoryStore();
        RawPayloadRoundTripResult.Matched matched = assertInstanceOf(
                RawPayloadRoundTripResult.Matched.class, new RawPayloadRoundTrip().check(new byte[0], store));
        assertEquals(0, store.rows.get(matched.reference()).length);

        MemoryStore untouched = new MemoryStore();
        assertInstanceOf(RawPayloadRoundTripResult.RejectedBeforeSave.class,
                new RawPayloadRoundTrip().check(null, untouched));
        assertEquals(0, untouched.saves);
        assertEquals(0, untouched.reads);
    }

    @Test
    void sameBodyTwiceUsesDifferentReferences() {
        MemoryStore store = new MemoryStore();
        byte[] payload = new byte[] {4, 5};
        RawPayloadRoundTrip roundTrip = new RawPayloadRoundTrip();

        RawPayloadRoundTripResult.Matched firstMatch = assertInstanceOf(
                RawPayloadRoundTripResult.Matched.class, roundTrip.check(payload, store));
        RawPayloadRef first = firstMatch.reference();
        payload[0] = 9;
        RawPayloadRef second = assertInstanceOf(
                RawPayloadRoundTripResult.Matched.class, roundTrip.check(new byte[] {4, 5}, store)).reference();

        assertNotEquals(first, second);
        assertArrayEquals(new byte[] {4, 5}, store.rows.get(first));
        assertEquals(2, store.rows.size());
    }

    @Test
    void storeMutationDoesNotReplaceOriginalBaseline() {
        byte[] input = new byte[] {1, 2, 3};
        MemoryStore store = new MemoryStore().mutateSavedBytes();

        RawPayloadRoundTripResult result = new RawPayloadRoundTrip().check(input, store);

        assertInstanceOf(RawPayloadRoundTripResult.Matched.class, result);
        assertArrayEquals(new byte[] {1, 2, 3}, input);
        assertArrayEquals(new byte[] {9, 2, 3}, store.handedToSave);
        assertEquals(1, store.reads);
    }

    @Test
    void saveFailureKeepsConnectionDiscardFlag() {
        MemoryStore store = new MemoryStore().saveResult(
                RawPayloadSaveResult.definiteFailure("未能开始本次保存事务", false));

        RawPayloadRoundTripResult.SaveFailed failed = assertInstanceOf(
                RawPayloadRoundTripResult.SaveFailed.class, new RawPayloadRoundTrip().check(new byte[] {1}, store));

        assertEquals(false, failed.connectionReusable());
        assertEquals(0, store.reads);
    }

    @Test
    void doesNotReadWhenConnectionMustBeDiscarded() {
        MemoryStore store = new MemoryStore().saveResult(
                RawPayloadSaveResult.accepted(RawPayloadRef.generate(), false));

        RawPayloadRoundTripResult result = new RawPayloadRoundTrip().check(new byte[] {1}, store);

        assertInstanceOf(RawPayloadRoundTripResult.ConnectionDiscarded.class, result);
        assertEquals(0, store.reads);
    }

    @Test
    void reportsLengthContentReadAndSaveOutcomesWithoutRetry() {
        RawPayloadRoundTrip roundTrip = new RawPayloadRoundTrip();
        assertInstanceOf(RawPayloadRoundTripResult.Mismatch.class,
                roundTrip.check(new byte[] {1}, new MemoryStore().returning(new byte[] {1, 2})));
        assertInstanceOf(RawPayloadRoundTripResult.Mismatch.class,
                roundTrip.check(new byte[] {1, 2}, new MemoryStore().returning(new byte[] {1, 9})));
        assertInstanceOf(RawPayloadRoundTripResult.ReadFailed.class,
                roundTrip.check(new byte[] {1}, new MemoryStore().readResult(RawPayloadReadResult.failed("读失败"))));
        MemoryStore failed = new MemoryStore().saveResult(RawPayloadSaveResult.definiteFailure("已回滚"));
        assertInstanceOf(RawPayloadRoundTripResult.SaveFailed.class, roundTrip.check(new byte[] {1}, failed));
        assertEquals(0, failed.reads);
        MemoryStore unknown = new MemoryStore().saveResult(RawPayloadSaveResult.commitUnknown("提交结果未知"));
        assertInstanceOf(RawPayloadRoundTripResult.CommitUnknown.class, roundTrip.check(new byte[] {1}, unknown));
        assertEquals(1, unknown.saves);
        assertEquals(0, unknown.reads);
    }

    private static final class MemoryStore implements RawPayloadStore {

        private final Map<RawPayloadRef, byte[]> rows = new LinkedHashMap<>();
        private final List<byte[]> saved = new ArrayList<>();
        private int saves;
        private int reads;
        private RawPayloadSaveResult forcedSave;
        private RawPayloadReadResult forcedRead;
        private byte[] replacement;
        private byte[] handedToSave;
        private boolean mutateSavedBytes;

        private MemoryStore mutateSavedBytes() {
            this.mutateSavedBytes = true;
            return this;
        }

        private MemoryStore saveResult(RawPayloadSaveResult result) {
            this.forcedSave = result;
            return this;
        }

        private MemoryStore readResult(RawPayloadReadResult result) {
            this.forcedRead = result;
            return this;
        }

        private MemoryStore returning(byte[] payload) {
            this.replacement = payload.clone();
            return this;
        }

        @Override
        public RawPayloadSaveResult save(byte[] payload) {
            saves++;
            byte[] received = payload.clone();
            if (mutateSavedBytes && payload.length > 0) {
                payload[0] = 9;
            }
            handedToSave = payload.clone();
            byte[] retained = mutateSavedBytes ? received : payload.clone();
            saved.add(retained);
            if (forcedSave != null) {
                return forcedSave;
            }
            RawPayloadRef reference = RawPayloadRef.generate();
            rows.put(reference, retained);
            return RawPayloadSaveResult.accepted(reference);
        }

        @Override
        public RawPayloadReadResult read(RawPayloadRef reference) {
            reads++;
            if (forcedRead != null) {
                return forcedRead;
            }
            byte[] stored = rows.get(reference);
            if (stored == null) {
                return RawPayloadReadResult.missing();
            }
            if (replacement != null) {
                return RawPayloadReadResult.found(replacement);
            }
            return RawPayloadReadResult.found(Arrays.copyOf(stored, stored.length));
        }
    }
}
