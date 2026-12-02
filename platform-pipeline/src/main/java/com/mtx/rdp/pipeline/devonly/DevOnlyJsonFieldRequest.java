package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * DEV_ONLY JSON 单字段请求。
 * <pre>
 * 1. rawPayload 是原始报文字节，解析不得改写它。
 * 2. 执行状态由映射匹配产生，请求里不接收 MAPPED 声明。
 * 3. 本类型不是生产链路。
 * 4. snapshotId 和 contractVersionId 在直接调用字段处理时只是请求上的值。
 *    独立运行器会先用固定快照做唯一解析，再用解析结果替换它们。
 * </pre>
 */
public record DevOnlyJsonFieldRequest(
        boolean devOnly,
        byte[] rawPayload,
        RawPayloadRef rawPayloadRef,
        String snapshotId,
        InternalContractVersionId contractVersionId,
        String fieldPath,
        List<DevOnlyFieldMapping> mappings,
        String taskId,
        Instant observedAt) {

    public DevOnlyJsonFieldRequest {
        if (rawPayload != null) {
            rawPayload = rawPayload.clone();
        }
        if (rawPayloadRef == null) {
            throw new IllegalArgumentException("DEV_ONLY 请求缺少原文引用");
        }
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 请求缺少 snapshotId");
        }
        if (contractVersionId == null || !contractVersionId.provided()) {
            throw new IllegalArgumentException("DEV_ONLY 请求缺少契约版本占位");
        }
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 请求缺少 fieldPath");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("DEV_ONLY 请求缺少 taskId");
        }
        if (observedAt == null) {
            throw new IllegalArgumentException("DEV_ONLY 请求缺少 observedAt");
        }
        if (mappings == null) {
            throw new IllegalArgumentException("映射配置不能为空");
        }
        for (DevOnlyFieldMapping mapping : mappings) {
            if (mapping == null) {
                throw new IllegalArgumentException("映射配置不能包含空项");
            }
        }
        mappings = List.copyOf(new ArrayList<>(mappings));
    }

    /**
     * 返回报文字节的副本。
     */
    @Override
    public byte[] rawPayload() {
        return rawPayload == null ? null : rawPayload.clone();
    }
}
