package com.mtx.rdp.pipeline.devonly;

/**
 * 一条 DEV_ONLY 字段映射。不是映射规则引擎，也不是正式标准字段目录。
 */
public record DevOnlyFieldMapping(
        String sourceFieldPath,
        String proposedType,
        String mappingVersionId,
        boolean allowsNormalization) {

    public DevOnlyFieldMapping {
        if (sourceFieldPath == null || sourceFieldPath.isBlank()) {
            throw new IllegalArgumentException("映射缺少源字段路径");
        }
        if (proposedType == null || proposedType.isBlank()) {
            throw new IllegalArgumentException("映射缺少目标类型");
        }
        if (mappingVersionId == null || mappingVersionId.isBlank()) {
            throw new IllegalArgumentException("映射缺少版本标识");
        }
    }
}
