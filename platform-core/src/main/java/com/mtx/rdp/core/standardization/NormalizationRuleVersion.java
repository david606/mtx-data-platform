package com.mtx.rdp.core.standardization;

/**
 * 标准化规则版本的逻辑状态
 * <pre>
 * 1. 只有“已分配”和“未分配”两种状态，没有“不适用”。
 * 2. 已分配必须带非空版本标识；未分配是明确的逻辑状态，不是空字符串或 NULL。
 * 3. 本类型不分配版本、不读取规则，也不选择快照。
 * </pre>
 */
public sealed interface NormalizationRuleVersion
    permits NormalizationRuleVersion.Assigned, NormalizationRuleVersion.Unassigned {

    NormalizationRuleVersion UNASSIGNED = new Unassigned();

    static NormalizationRuleVersion assigned(String versionId) {
        return new Assigned(versionId);
    }

    static NormalizationRuleVersion unassigned() {
        return UNASSIGNED;
    }

    /**
     * 已分配的标准化规则版本。
     */
    record Assigned(String versionId) implements NormalizationRuleVersion {

        public Assigned {
            if (versionId == null || versionId.isBlank()) {
                throw new IllegalArgumentException("已分配的标准化规则版本必须带非空标识");
            }
        }
    }

    /**
     * 未分配的标准化规则版本。未分配仍然占用身份中的一个状态。
     */
    record Unassigned() implements NormalizationRuleVersion {
    }
}
