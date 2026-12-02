package com.mtx.rdp.writer.devonly.json;

import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import java.util.List;

/**
 * 任务提交时写入库内的快照副本。不是快照注册中心读取结果。
 */
public record DevOnlyJsonTaskSnapshotCopy(
        String snapshotId,
        String snapshotRevision,
        String contractFamilyId,
        ExternalContractVersion externalVersion,
        List<SnapshotContractVersionEntry> entries,
        List<DevOnlyJsonFieldMappingCopy> fieldMappings,
        DevOnlyJsonSnapshotCopyStatus status) {

    public DevOnlyJsonTaskSnapshotCopy {
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("快照副本缺少 snapshotId");
        }
        if (snapshotRevision == null || snapshotRevision.isBlank()) {
            throw new IllegalArgumentException("快照副本缺少 snapshotRevision");
        }
        if (contractFamilyId == null || contractFamilyId.isBlank() || externalVersion == null) {
            throw new IllegalArgumentException("快照副本缺少契约家族或外部版本");
        }
        com.mtx.rdp.core.contract.ContractFamilyId.of(contractFamilyId);
        if (entries == null || fieldMappings == null || status == null) {
            throw new IllegalArgumentException("快照副本不完整");
        }
        entries = List.copyOf(entries);
        fieldMappings = List.copyOf(fieldMappings);
    }
}