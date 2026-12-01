package com.mtx.rdp.writer.ods;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawMessage;
import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsRawRepository;
import com.mtx.rdp.core.ods.OdsRawSaveResult;
import com.mtx.rdp.core.ods.OdsStatusResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;
import com.mtx.rdp.writer.doris.DorisOdsIndexRecord;
import com.mtx.rdp.writer.doris.DorisWriteOutcome;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class OdsIngestionTest {

    @Test
    void mysqlFailureDoesNotPublishAndSuccessCanBeQueried() {
        MemoryRepository repository = new MemoryRepository();
        AtomicInteger publishes = new AtomicInteger();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            publishes.incrementAndGet();
            assertFalse(record.rawPayloadReference().contains("甲"));
            return DorisWriteOutcome.succeeded(record.ingestionId(), 1);
        });
        repository.insertFailure = true;
        OdsRawMessage message = message("甲".getBytes(StandardCharsets.UTF_8));

        OdsIngestionResult failed = ingestion.accept(message);
        OdsIngestionResult indexed = ingestion.accept(message);
        OdsStoredRaw stored = assertInstanceOf(
                OdsRawReadResult.Found.class, ingestion.association(message.ingestionId())).stored();

        assertEquals(OdsIngestionResult.Kind.MYSQL_FAILED, failed.kind());
        assertFalse(failed.dorisCalled());
        assertEquals(OdsIngestionResult.Kind.INDEXED, indexed.kind());
        assertEquals(1, publishes.get());
        assertArrayEquals(message.payload(), stored.payload());
        assertEquals(message.rawPayloadReference(), stored.rawPayloadReference());
        assertEquals(OdsIngestionStatus.INDEXED, stored.status());
    }

    @Test
    void dorisFailureKeepsTheBodyAndUnknownBlocksReplay() {
        MemoryRepository repository = new MemoryRepository();
        List<String> labels = new ArrayList<>();
        OdsIngestion failedIngestion = new OdsIngestion(repository, record -> {
            labels.add(record.ingestionId());
            return DorisWriteOutcome.failed(record.ingestionId(), "Doris 拒绝了本次写入");
        });
        OdsRawMessage message = message("alpha".getBytes(StandardCharsets.UTF_8));
        OdsIngestionResult failed = failedIngestion.accept(message);

        OdsIngestion unknownIngestion = new OdsIngestion(repository, record -> {
            labels.add(record.ingestionId());
            return DorisWriteOutcome.unknown(record.ingestionId(), "请求超时，结果未知");
        });
        OdsIngestionResult unknown = unknownIngestion.accept(message);
        OdsIngestionResult replay = unknownIngestion.accept(message);

        assertEquals(OdsIngestionResult.Kind.INDEX_FAILED, failed.kind());
        assertEquals(OdsIngestionResult.Kind.INDEX_UNKNOWN, unknown.kind());
        assertEquals(OdsIngestionResult.Kind.REPLAY_BLOCKED, replay.kind());
        assertFalse(replay.dorisCalled());
        assertEquals(List.of(message.ingestionId(), message.ingestionId()), labels);
        assertEquals(OdsIngestionStatus.INDEX_UNKNOWN, repository.only().status());
        assertArrayEquals(message.payload(), repository.only().payload());
    }

    @Test
    void mysqlUnknownDoesNotPublish() {
        MemoryRepository repository = new MemoryRepository();
        repository.commitUnknown = true;
        AtomicInteger publishes = new AtomicInteger();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            publishes.incrementAndGet();
            return DorisWriteOutcome.succeeded(record.ingestionId(), 1);
        });

        OdsIngestionResult result = ingestion.accept(message("alpha".getBytes(StandardCharsets.UTF_8)));

        assertEquals(OdsIngestionResult.Kind.MYSQL_UNKNOWN, result.kind());
        assertEquals(0, publishes.get());
    }

    @Test
    void duplicatePublishesStoredMetadataAndMetadataDriftConflicts() {
        MemoryRepository repository = new MemoryRepository();
        List<DorisOdsIndexRecord> published = new ArrayList<>();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            published.add(record);
            return DorisWriteOutcome.succeeded(record.ingestionId(), 1);
        });
        byte[] payload = "alpha".getBytes(StandardCharsets.UTF_8);
        OdsRawMessage first = message(payload);

        OdsIngestionResult indexed = ingestion.accept(first);
        OdsIngestionResult again = ingestion.accept(first);
        OdsIngestionResult store = ingestion.accept(copy(first, first.sourceEventId(), "store-2", first.messageType(), first.receivedAt()));
        OdsIngestionResult event = ingestion.accept(copy(first, "evt-2", first.storeId(), first.messageType(), first.receivedAt()));
        OdsIngestionResult type = ingestion.accept(copy(first, first.sourceEventId(), first.storeId(), "order.updated", first.receivedAt()));
        OdsIngestionResult received = ingestion.accept(copy(
                first, first.sourceEventId(), first.storeId(), first.messageType(), first.receivedAt().plusMillis(1)));

        assertEquals(OdsIngestionResult.Kind.INDEXED, indexed.kind());
        assertEquals(OdsIngestionResult.Kind.ALREADY_INDEXED, again.kind());
        assertFalse(again.dorisCalled());
        assertEquals(OdsIngestionResult.Kind.CONFLICT, store.kind());
        assertEquals(OdsIngestionResult.Kind.CONFLICT, event.kind());
        assertEquals(OdsIngestionResult.Kind.CONFLICT, type.kind());
        assertEquals(OdsIngestionResult.Kind.CONFLICT, received.kind());
        assertEquals(1, published.size());
        assertEquals("store-1", published.get(0).storeId());
        assertEquals("evt-1", published.get(0).sourceEventId());
        assertEquals("order.created", published.get(0).messageType());
        assertEquals(first.receivedAt(), published.get(0).receivedAt());
        assertEquals(first.ingestionId(), published.get(0).ingestionId());
        assertEquals("store-1", repository.only().storeId());
    }

    @Test
    void failedIndexRetriesSameIdentityAndUnknownOrPartialDoesNot() {
        MemoryRepository repository = new MemoryRepository();
        List<DorisOdsIndexRecord> published = new ArrayList<>();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            published.add(record);
            if (published.size() == 1) {
                return DorisWriteOutcome.failed(record.ingestionId(), "Doris 拒绝了本次写入");
            }
            return DorisWriteOutcome.partial(record.ingestionId(), 1, 0, "部分成功");
        });
        OdsRawMessage first = message("alpha".getBytes(StandardCharsets.UTF_8));

        OdsIngestionResult failed = ingestion.accept(first);
        OdsIngestionResult retried = ingestion.accept(first);
        OdsIngestionResult blocked = ingestion.accept(first);

        assertEquals(OdsIngestionResult.Kind.INDEX_FAILED, failed.kind());
        assertEquals(OdsIngestionResult.Kind.INDEX_UNKNOWN, retried.kind());
        assertEquals(OdsIngestionResult.Kind.REPLAY_BLOCKED, blocked.kind());
        assertFalse(blocked.dorisCalled());
        assertEquals(2, published.size());
        assertEquals(first.ingestionId(), published.get(0).ingestionId());
        assertEquals(first.ingestionId(), published.get(1).ingestionId());
        assertEquals("store-1", published.get(1).storeId());
    }

    @Test
    void consecutiveDefiniteFailuresStayFailedAndStillAllowTheSameIdentity() {
        MemoryRepository repository = new MemoryRepository();
        List<String> labels = new ArrayList<>();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            labels.add(record.ingestionId());
            if (labels.size() < 4) {
                return DorisWriteOutcome.failed(record.ingestionId(), "Doris 拒绝了本次写入");
            }
            return DorisWriteOutcome.succeeded(record.ingestionId(), 1);
        });
        OdsRawMessage first = message("alpha".getBytes(StandardCharsets.UTF_8));

        OdsIngestionResult second = ingestion.accept(first);
        OdsIngestionResult third = ingestion.accept(first);
        OdsIngestionResult fourth = ingestion.accept(first);
        OdsIngestionResult recovered = ingestion.accept(first);

        assertEquals(OdsIngestionResult.Kind.INDEX_FAILED, second.kind());
        assertEquals(OdsIngestionResult.Kind.INDEX_FAILED, third.kind());
        assertEquals(OdsIngestionResult.Kind.INDEX_FAILED, fourth.kind());
        assertEquals(OdsIngestionResult.Kind.INDEXED, recovered.kind());
        assertEquals(List.of(first.ingestionId(), first.ingestionId(), first.ingestionId(), first.ingestionId()), labels);
        assertEquals(OdsIngestionStatus.INDEXED, repository.only().status());
    }

    @Test
    void statusUpdateFailureAfterSuccessDoesNotReplay() {
        MemoryRepository repository = new MemoryRepository();
        repository.failNextIndexedUpdate = true;
        AtomicInteger publishes = new AtomicInteger();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            publishes.incrementAndGet();
            return DorisWriteOutcome.succeeded(record.ingestionId(), 1);
        });
        OdsRawMessage first = message("alpha".getBytes(StandardCharsets.UTF_8));

        OdsIngestionResult firstResult = ingestion.accept(first);
        OdsIngestionResult second = ingestion.accept(first);

        assertEquals(OdsIngestionResult.Kind.REPLAY_BLOCKED, firstResult.kind());
        assertEquals(OdsIngestionResult.Kind.REPLAY_BLOCKED, second.kind());
        assertFalse(second.dorisCalled());
        assertEquals(1, publishes.get());
        assertEquals(OdsIngestionStatus.INDEX_UNKNOWN, repository.only().status());
    }

    @Test
    void unknownDorisResultBlocksTheNextDelivery() {
        MemoryRepository repository = new MemoryRepository();
        AtomicInteger publishes = new AtomicInteger();
        OdsIngestion ingestion = new OdsIngestion(repository, record -> {
            publishes.incrementAndGet();
            return DorisWriteOutcome.unknown(record.ingestionId(), "请求超时，结果未知");
        });
        OdsRawMessage first = message("alpha".getBytes(StandardCharsets.UTF_8));

        OdsIngestionResult unknown = ingestion.accept(first);
        OdsIngestionResult replay = ingestion.accept(first);

        assertEquals(OdsIngestionResult.Kind.INDEX_UNKNOWN, unknown.kind());
        assertEquals(OdsIngestionResult.Kind.REPLAY_BLOCKED, replay.kind());
        assertFalse(replay.dorisCalled());
        assertEquals(1, publishes.get());
    }

    private static OdsRawMessage copy(
            OdsRawMessage source, String eventId, String storeId, String messageType, Instant receivedAt) {
        return new OdsRawMessage(
                source.sourceSystem(), source.sourceMessageId(), eventId, storeId, messageType,
                receivedAt, source.payloadFormat(), source.payload());
    }

    private static OdsRawMessage message(byte[] payload) {
        return new OdsRawMessage(
                "pos", "msg-1", "evt-1", "store-1", "order.created",
                Instant.parse("2026-12-01T02:03:04.005Z"), OdsRawMessage.FORMAT_UTF8, payload);
    }

    private static final class MemoryRepository implements OdsRawRepository {

        private OdsStoredRaw stored;

        private boolean insertFailure;

        private boolean commitUnknown;

        private boolean failNextIndexedUpdate;

        @Override
        public OdsRawSaveResult insert(OdsRawMessage message) {
            if (insertFailure) {
                insertFailure = false;
                return new OdsRawSaveResult.DefiniteFailure("原文写入失败");
            }
            if (commitUnknown) {
                return new OdsRawSaveResult.CommitUnknown("原文提交结果未知");
            }
            if (stored == null) {
                stored = copy(message, OdsIngestionStatus.BODY_STORED);
                return new OdsRawSaveResult.Inserted(stored);
            }
            if (!stored.payloadSha256().equals(message.payloadSha256())
                    || !Arrays.equals(stored.payload(), message.payload())) {
                return new OdsRawSaveResult.Conflict(message.ingestionId(), "同一个来源消息的正文摘要不一致");
            }
            if (!stored.sameBodyAndIndexMetadata(message)) {
                return new OdsRawSaveResult.Conflict(message.ingestionId(), "同一个来源消息的索引元数据不一致");
            }
            return new OdsRawSaveResult.Existing(stored);
        }

        @Override
        public OdsStatusResult updateStatus(String ingestionId, OdsIngestionStatus expected, OdsIngestionStatus next) {
            if (expected == null || !expected.allowsTransitionTo(next)) {
                return new OdsStatusResult.DefiniteFailure("原文状态不允许这样迁移");
            }
            if (next == OdsIngestionStatus.INDEXED && failNextIndexedUpdate) {
                failNextIndexedUpdate = false;
                return new OdsStatusResult.DefiniteFailure("状态更新失败");
            }
            if (stored == null || !stored.ingestionId().equals(ingestionId) || stored.status() != expected) {
                return new OdsStatusResult.DefiniteFailure("原文状态已变化，本次不改写");
            }
            stored = new OdsStoredRaw(
                    stored.ingestionId(), stored.sourceSystem(), stored.sourceMessageId(), stored.sourceEventId(),
                    stored.storeId(), stored.messageType(), stored.receivedAt(), stored.payloadFormat(),
                    stored.payloadByteLength(), stored.payloadSha256(), stored.payload(), stored.rawPayloadReference(), next);
            return new OdsStatusResult.Updated(next);
        }

        @Override
        public OdsRawReadResult findByIngestionId(String ingestionId) {
            if (stored == null || !stored.ingestionId().equals(ingestionId)) {
                return new OdsRawReadResult.Absent(ingestionId);
            }
            return new OdsRawReadResult.Found(stored);
        }

        private OdsStoredRaw only() {
            return stored;
        }

        private static OdsStoredRaw copy(OdsRawMessage message, OdsIngestionStatus status) {
            byte[] payload = message.payload();
            return new OdsStoredRaw(
                    message.ingestionId(), message.sourceSystem(), message.sourceMessageId(), message.sourceEventId(),
                    message.storeId(), message.messageType(), message.receivedAt(), message.payloadFormat(),
                    payload.length, message.payloadSha256(), payload, message.rawPayloadReference(), status);
        }
    }
}
