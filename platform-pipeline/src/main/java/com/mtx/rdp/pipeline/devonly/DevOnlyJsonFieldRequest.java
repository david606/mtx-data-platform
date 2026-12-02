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
        if (mappings == null) {
            throw new IllegalArgumentException("映射配置不能为空");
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
