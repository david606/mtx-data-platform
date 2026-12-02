package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.contract.ContractFamilyId;
import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import java.util.List;

/**
 * 当前 DEV_ONLY 运行环境中的一份测试配置快照。
 * <pre>
 * 1. 同时固定契约版本条目和字段映射。这不是已发布生产快照的读取结果。
 * 2. 集合在构造时复制。发布只改变状态，不改变 snapshotId、修订标识、条目和映射。
 * 3. 内存注册表不是持久化配置中心。进程结束后不能恢复。
 * 4. 标准化规则版本类型已经存在，但本快照不选择规则。登记仍使用未分配规则版本。
 * </pre>
 */
public record DevOnlyFixedSnapshot(
        String snapshotId,
        ContractFamilyId contractFamilyId,
        ExternalContractVersion externalVersion,
        List<SnapshotContractVersionEntry> entries,
        List<DevOnlyFieldMapping> fieldMappings,
        DevOnlySnapshotStatus status,
        String snapshotRevision) {

    public DevOnlyFixedSnapshot {
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("已固定的 snapshotId 不能为空");
        }
        if (contractFamilyId == null || externalVersion == null) {
            throw new IllegalArgumentException("已固定快照缺少契约家族或外部版本");
        }
        if (entries == null || fieldMappings == null) {
            throw new IllegalArgumentException("已固定快照的条目或字段映射不能为空引用");
        }
        if (status == null) {
            throw new IllegalArgumentException("已固定快照缺少状态");
        }
        if (snapshotRevision == null || snapshotRevision.isBlank()) {
            throw new IllegalArgumentException("已固定快照缺少版本标识");
        }
        List<SnapshotContractVersionEntry> copiedEntries = List.copyOf(entries);
        for (SnapshotContractVersionEntry entry : copiedEntries) {
            if (!snapshotId.equals(entry.snapshotId())) {
                throw new IllegalArgumentException("契约条目的 snapshotId 与快照不一致");
            }
            if (!contractFamilyId.equals(entry.contractFamilyId())) {
                throw new IllegalArgumentException("契约条目的契约家族与快照不一致");
            }
            if (!externalVersion.equals(entry.externalVersion())) {
                throw new IllegalArgumentException("契约条目的外部版本与快照不一致");
            }
        }
        entries = copiedEntries;
        fieldMappings = List.copyOf(fieldMappings);
    }

    /**
     * 再复制一份相同内容。调用方随后修改自己的集合，不会改变这一份。
     */
    public DevOnlyFixedSnapshot copy() {
        return new DevOnlyFixedSnapshot(
                snapshotId,
                contractFamilyId,
                externalVersion,
                entries,
                fieldMappings,
                status,
                snapshotRevision);
    }

    /**
     * 注册副本。状态固定为已注册，其余内容不变。
     */
    public DevOnlyFixedSnapshot asRegistered() {
        return new DevOnlyFixedSnapshot(
                snapshotId,
                contractFamilyId,
                externalVersion,
                entries,
                fieldMappings,
                DevOnlySnapshotStatus.REGISTERED,
                snapshotRevision);
    }

    /**
     * 发布副本。只把状态改为已发布，不生成另一份配置内容。
     */
    public DevOnlyFixedSnapshot asPublished() {
        return new DevOnlyFixedSnapshot(
                snapshotId,
                contractFamilyId,
                externalVersion,
                entries,
                fieldMappings,
                DevOnlySnapshotStatus.PUBLISHED,
                snapshotRevision);
    }
}
