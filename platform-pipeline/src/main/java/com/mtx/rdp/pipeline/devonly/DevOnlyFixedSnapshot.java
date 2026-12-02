package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.contract.ContractFamilyId;
import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import java.util.List;

/**
 * 提交时固定的 DEV_ONLY 测试快照。
 * <pre>
 * 1. 这不是已发布快照的读取结果，也不是快照选择服务。
 * 2. 条目在提交时复制。执行只使用这份副本，不改读另一份快照。
 * 3. 内部契约版本要等 ContractVersionUniqueness 在这份副本里唯一解析之后才成立。
 * </pre>
 */
public record DevOnlyFixedSnapshot(
        String snapshotId,
        ContractFamilyId contractFamilyId,
        ExternalContractVersion externalVersion,
        List<SnapshotContractVersionEntry> entries) {

    public DevOnlyFixedSnapshot {
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("已固定的 snapshotId 不能为空");
        }
        if (contractFamilyId == null || externalVersion == null || entries == null) {
            throw new IllegalArgumentException("已固定快照不完整");
        }
        entries = List.copyOf(entries);
    }
}
