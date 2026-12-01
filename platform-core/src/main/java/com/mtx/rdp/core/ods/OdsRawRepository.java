package com.mtx.rdp.core.ods;

/**
 * ODS 原始正文的持久化边界。
 * <pre>
 * 1. 实现保存完整正文字节，并记录长度、格式和 SHA-256。
 * 2. 重复来源消息不覆盖已有正文。
 * 3. 本接口不暴露数据库产品，也不把正文交给 Doris。
 * </pre>
 */
public interface OdsRawRepository {

    OdsRawSaveResult insert(OdsRawMessage message);

    OdsStatusResult updateStatus(String ingestionId, OdsIngestionStatus expected, OdsIngestionStatus next);

    OdsRawReadResult findByIngestionId(String ingestionId);
}
