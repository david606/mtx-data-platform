package com.mtx.rdp.writer.devonly.json;

/**
 * 任务提交时固定的字段映射副本。语义与 pipeline {@code DevOnlyFieldMapping} 一致，供 Writer 边界使用。
 */
public record DevOnlyJsonFieldMappingCopy(
        String sourceFieldPath,
        String proposedType,
        String mappingVersionId,
        boolean allowsNormalization) {

    public DevOnlyJsonFieldMappingCopy {
        if (sourceFieldPath == null || sourceFieldPath.isBlank()) {
            throw new IllegalArgumentException("映射副本缺少源字段路径");
        }
        if (proposedType == null || proposedType.isBlank()) {
            throw new IllegalArgumentException("映射副本缺少目标类型");
        }
        if (mappingVersionId == null || mappingVersionId.isBlank()) {
            throw new IllegalArgumentException("映射副本缺少版本标识");
        }
    }
}