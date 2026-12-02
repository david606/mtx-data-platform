package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import java.time.Instant;
import java.util.Optional;

/**
 * DEV_ONLY 单字段登记请求。
 * <pre>
 * 1. 原始报文字节就是这一个字段的字面量，不解析 JSON，也不按 fieldPath 从报文里取值。
 * 2. 执行状态、映射版本、冲突决定和建议类型由夹具声明。这里没有映射器。
 * 3. 本类型不是生产链路。
 * </pre>
 */
public record DevOnlyRegistrationRequest(
        boolean devOnly,
        RawPayloadRef rawPayloadRef,
        String snapshotId,
        InternalContractVersionId contractVersionId,
        String fieldPath,
        byte[] rawPayload,
        FieldExecutionStatus executionStatus,
        Optional<String> mappingVersionId,
        Optional<String> conflictDecisionId,
        Optional<String> proposedType,
        String taskId,
        Instant observedAt) {

    public DevOnlyRegistrationRequest {
        if (rawPayload != null) {
            rawPayload = rawPayload.clone();
        }
        if (mappingVersionId == null || conflictDecisionId == null || proposedType == null) {
            throw new IllegalArgumentException("夹具分类的可选字段不能用 null 表示缺失");
        }
    }

    /**
     * 返回报文字节的副本。调用方修改返回值不会改写请求内部报文。
     */
    @Override
    public byte[] rawPayload() {
        return rawPayload == null ? null : rawPayload.clone();
    }
}
