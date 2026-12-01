package com.mtx.rdp.writer.ods;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawMessage;
import com.mtx.rdp.core.ods.OdsRawReadResult;
import com.mtx.rdp.core.ods.OdsRawRepository;
import com.mtx.rdp.core.ods.OdsRawSaveResult;
import com.mtx.rdp.core.ods.OdsStatusResult;
import com.mtx.rdp.core.ods.OdsStoredRaw;
import com.mtx.rdp.writer.doris.DorisOdsIndexRecord;
import com.mtx.rdp.writer.doris.DorisWriteOutcome;

/**
 * 先保存 MySQL 原文，再写 Doris ODS 索引。
 * <pre>
 * 1. Doris 调用使用已有的 ingestion_id 作为标签。
 * 2. MySQL 没有成功提交时不调用 Doris。
 * 3. 索引已确认或结果未知时，重复消息不再调用 Doris。
 * 4. 明确索引失败保留正文，后续仍用同一个身份。
 * </pre>
 */
public final class OdsIngestion {

    private static final String PUBLISHED = OdsIngestionStatus.INDEXED.name();

    private final OdsRawRepository repository;

    private final OdsIndexPublisher indexPublisher;

    public OdsIngestion(OdsRawRepository repository, OdsIndexPublisher indexPublisher) {
        if (repository == null || indexPublisher == null) {
            throw new IllegalArgumentException("ODS 摄取依赖不能为空");
        }
        this.repository = repository;
        this.indexPublisher = indexPublisher;
    }

    public OdsIngestionResult accept(OdsRawMessage message) {
        if (message == null) {
            return OdsIngestionResult.rejected("原文消息不能为空");
        }
        OdsRawSaveResult saved = repository.insert(message);
        if (saved instanceof OdsRawSaveResult.DefiniteFailure failure) {
            return new OdsIngestionResult(OdsIngestionResult.Kind.MYSQL_FAILED, message.ingestionId(), failure.detail(), false);
        }
        if (saved instanceof OdsRawSaveResult.CommitUnknown unknown) {
            return new OdsIngestionResult(OdsIngestionResult.Kind.MYSQL_UNKNOWN, message.ingestionId(), unknown.detail(), false);
        }
        if (saved instanceof OdsRawSaveResult.Conflict conflict) {
            return new OdsIngestionResult(OdsIngestionResult.Kind.CONFLICT, conflict.ingestionId(), conflict.detail(), false);
        }
        OdsStoredRaw stored = saved instanceof OdsRawSaveResult.Inserted inserted
                ? inserted.stored()
                : ((OdsRawSaveResult.Existing) saved).stored();
        if (stored.status() == OdsIngestionStatus.INDEXED) {
            return new OdsIngestionResult(OdsIngestionResult.Kind.ALREADY_INDEXED, stored.ingestionId(), "索引已经确认", false);
        }
        if (stored.status() == OdsIngestionStatus.INDEX_UNKNOWN) {
            return new OdsIngestionResult(
                    OdsIngestionResult.Kind.REPLAY_BLOCKED, stored.ingestionId(), "索引结果未知，禁止换身份重放", false);
        }
        return publish(message, stored.status());
    }

    public OdsRawReadResult association(String ingestionId) {
        return repository.findByIngestionId(ingestionId);
    }

    private OdsIngestionResult publish(OdsRawMessage message, OdsIngestionStatus expected) {
        DorisWriteOutcome outcome = indexPublisher.publish(DorisOdsIndexRecord.fromMessage(message, PUBLISHED));
        if (outcome instanceof DorisWriteOutcome.Succeeded) {
            return afterDoris(message, expected, OdsIngestionStatus.INDEXED, OdsIngestionResult.Kind.INDEXED, "索引已写入");
        }
        if (outcome instanceof DorisWriteOutcome.Failed failed) {
            return afterDoris(message, expected, OdsIngestionStatus.INDEX_FAILED,
                    OdsIngestionResult.Kind.INDEX_FAILED, failed.detail());
        }
        String detail = outcome instanceof DorisWriteOutcome.Unknown unknown
                ? unknown.detail()
                : ((DorisWriteOutcome.Partial) outcome).detail();
        return afterDoris(message, expected, OdsIngestionStatus.INDEX_UNKNOWN,
                OdsIngestionResult.Kind.INDEX_UNKNOWN, detail);
    }

    private OdsIngestionResult afterDoris(
            OdsRawMessage message,
            OdsIngestionStatus expected,
            OdsIngestionStatus next,
            OdsIngestionResult.Kind kind,
            String detail) {
        OdsStatusResult updated = repository.updateStatus(message.ingestionId(), expected, next);
        if (updated instanceof OdsStatusResult.Updated) {
            return new OdsIngestionResult(kind, message.ingestionId(), detail, true);
        }
        String statusDetail = updated instanceof OdsStatusResult.CommitUnknown unknown
                ? unknown.detail()
                : ((OdsStatusResult.DefiniteFailure) updated).detail();
        return new OdsIngestionResult(OdsIngestionResult.Kind.STATUS_UNKNOWN, message.ingestionId(), statusDetail, true);
    }
}
