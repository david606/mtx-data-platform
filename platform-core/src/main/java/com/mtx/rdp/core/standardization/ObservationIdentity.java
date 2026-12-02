package com.mtx.rdp.core.standardization;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 字段观察事实的四段身份
 * <pre>
 * 1. 只由 rawPayloadRef、snapshotId、contractVersionId 和 fieldPath 组成。
 * 2. parserVersion、taskId、taskAttemptId、executionId、processingId 不进入身份。
 * 3. contractVersionId 必须是已提供的内部版本；snapshotId 和 fieldPath 不得为空白。
 * 4. 本类型不读取快照、不提取字段，也不访问数据库。
 * </pre>
 */
public record ObservationIdentity(
        RawPayloadRef rawPayloadRef,
        String snapshotId,
        InternalContractVersionId contractVersionId,
        String fieldPath) {

    public ObservationIdentity {
        if (rawPayloadRef == null) {
            throw new IllegalArgumentException("观察身份缺少原文引用");
        }
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("观察身份缺少 snapshotId");
        }
        if (contractVersionId == null || !contractVersionId.provided()) {
            throw new IllegalArgumentException("观察身份必须带已提供的内部契约版本");
        }
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new IllegalArgumentException("观察身份缺少具体 fieldPath");
        }
    }
}
