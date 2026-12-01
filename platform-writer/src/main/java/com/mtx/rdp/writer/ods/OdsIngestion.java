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
 * 3. 重复消息的索引只使用 MySQL 已保存的元数据。本次消息不能改写它。
 * 4. 索引已确认或结果未知时不再调用 Doris。明确失败只沿用原身份重试。
 * 5. 没有跨进程锁。两个 Worker 仍可能同时发出同一次加载。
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
        if (saved instanceof OdsRawSaveResult.Existing && !stored.sameBodyAndIndexMetadata(message)) {
            return new OdsIngestionResult(
                OdsIngestionResult.Kind.CONFLICT, stored.ingestionId(), "同一个来源消息的索引元数据不一致", false);
        }
        if (stored.status() == OdsIngestionStatus.INDEXED) {
            return new OdsIngestionResult(OdsIngestionResult.Kind.ALREADY_INDEXED, stored.ingestionId(), "索引已经确认", false);
        }
        if (stored.status() == OdsIngestionStatus.INDEX_UNKNOWN) {
            return new OdsIngestionResult(
                OdsIngestionResult.Kind.REPLAY_BLOCKED, stored.ingestionId(), "索引结果未知，禁止自动重放", false);
        }
        if (stored.status() != OdsIngestionStatus.BODY_STORED && stored.status() != OdsIngestionStatus.INDEX_FAILED) {
            return new OdsIngestionResult(
                OdsIngestionResult.Kind.CONFLICT, stored.ingestionId(), "原文状态不能发布索引", false);
        }
        return publish(stored);
    }

    public OdsRawReadResult association(String ingestionId) {
        return repository.findByIngestionId(ingestionId);
    }

    private OdsIngestionResult publish(OdsStoredRaw stored) {
        DorisWriteOutcome outcome = indexPublisher.publish(DorisOdsIndexRecord.fromStored(stored, PUBLISHED));
        if (outcome instanceof DorisWriteOutcome.Succeeded) {
            return recordKnownSuccess(stored);
        }
        if (outcome instanceof DorisWriteOutcome.Failed failed) {
            if (stored.status() == OdsIngestionStatus.INDEX_FAILED) {
                return new OdsIngestionResult(
                    OdsIngestionResult.Kind.INDEX_FAILED, stored.ingestionId(), failed.detail(), true);
            }
            return recordStatus(stored, OdsIngestionStatus.INDEX_FAILED, OdsIngestionResult.Kind.INDEX_FAILED, failed.detail());
        }
        String detail = outcome instanceof DorisWriteOutcome.Unknown unknown
            ? unknown.detail()
            : ((DorisWriteOutcome.Partial) outcome).detail();
        return recordStatus(stored, OdsIngestionStatus.INDEX_UNKNOWN, OdsIngestionResult.Kind.INDEX_UNKNOWN, detail);
    }

    private OdsIngestionResult recordKnownSuccess(OdsStoredRaw stored) {
        OdsStatusResult updated = repository.updateStatus(
            stored.ingestionId(), stored.status(), OdsIngestionStatus.INDEXED);
        if (updated instanceof OdsStatusResult.Updated) {
            return new OdsIngestionResult(OdsIngestionResult.Kind.INDEXED, stored.ingestionId(), "索引已写入", true);
        }
        if (updated instanceof OdsStatusResult.CommitUnknown) {
            return new OdsIngestionResult(
                OdsIngestionResult.Kind.STATUS_UNKNOWN,
                stored.ingestionId(),
                "索引已写入，但状态提交结果未知，本次不再发布",
                true);
        }
        OdsStatusResult blocked = repository.updateStatus(stored.ingestionId(), stored.status(), OdsIngestionStatus.INDEX_UNKNOWN);
        if (blocked instanceof OdsStatusResult.Updated) {
            return new OdsIngestionResult(
                OdsIngestionResult.Kind.REPLAY_BLOCKED,
                stored.ingestionId(),
                "索引已写入，状态未能记为已确认，已禁止自动重放",
                true);
        }
        return new OdsIngestionResult(
            OdsIngestionResult.Kind.STATUS_UNKNOWN,
            stored.ingestionId(),
            "索引已写入，状态未能禁止自动重放",
            true);
    }

    private OdsIngestionResult recordStatus(
        OdsStoredRaw stored, OdsIngestionStatus next, OdsIngestionResult.Kind kind, String detail) {
        OdsStatusResult updated = repository.updateStatus(stored.ingestionId(), stored.status(), next);
        if (updated instanceof OdsStatusResult.Updated) {
            return new OdsIngestionResult(kind, stored.ingestionId(), detail, true);
        }
        return new OdsIngestionResult(
            OdsIngestionResult.Kind.STATUS_UNKNOWN, stored.ingestionId(), "索引结果未能写回原文状态", true);
    }
}
