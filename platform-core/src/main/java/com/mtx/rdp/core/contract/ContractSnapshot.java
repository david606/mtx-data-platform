package com.mtx.rdp.core.contract;

import java.util.List;

/**
 * 一次处理开始时已经固定的候选契约集合。
 * <pre>
 * 1. 只保存 snapshotId、查找使用的契约家族和候选条目。
 * 2. 候选条目各自带有外部版本，本类型没有报文外部版本。
 * 3. 条目在构造时复制，后续阶段不从这里重新读取存储。
 * </pre>
 */
public record ContractSnapshot(
        String snapshotId,
        ContractFamilyId contractFamilyId,
        List<SnapshotContractVersionEntry> entries) {

    public ContractSnapshot {
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("已固定的 snapshotId 不能为空");
        }
        if (contractFamilyId == null) {
            throw new IllegalArgumentException("已固定快照的契约家族不能为空");
        }
        if (entries == null) {
            throw new IllegalArgumentException("已固定快照的候选条目不能为空引用");
        }
        List<SnapshotContractVersionEntry> copied = List.copyOf(entries);
        for (SnapshotContractVersionEntry entry : copied) {
            if (!snapshotId.equals(entry.snapshotId())) {
                throw new IllegalArgumentException("候选条目的 snapshotId 与已固定 snapshotId 不一致");
            }
        }
        entries = copied;
    }
}
