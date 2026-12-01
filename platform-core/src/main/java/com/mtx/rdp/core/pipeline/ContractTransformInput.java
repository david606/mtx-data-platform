package com.mtx.rdp.core.pipeline;

/**
 * 已经解析出唯一内部契约版本后的转换输入。
 * 只携带本次快照标识、内部版本和原始报文，不包含新的业务字段映射。
 */
public record ContractTransformInput(String snapshotId, String contractVersionId, IngestedPayload ingested) {

    public ContractTransformInput {
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("转换使用的 snapshotId 不能为空");
        }
        if (contractVersionId == null || contractVersionId.isBlank()) {
            throw new IllegalArgumentException("转换使用的内部契约版本不能为空");
        }
        if (ingested == null) {
            throw new IllegalArgumentException("转换使用的原始报文不能为空");
        }
    }
}
