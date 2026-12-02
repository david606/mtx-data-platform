package com.mtx.rdp.core.standardization;

/**
 * 换算规则版本的逻辑状态
 * <pre>
 * 1. 有“已分配”“未分配”“不适用”三种状态。
 * 2. 已分配必须带非空版本标识；未分配和不适用都没有版本标识，但不是同一个状态。
 * 3. NO_CONVERT 只表示不适用，不是版本号，也不是未分配。
 * </pre>
 */
public sealed interface ConversionRuleVersion
        permits ConversionRuleVersion.Assigned,
        ConversionRuleVersion.Unassigned,
        ConversionRuleVersion.NotApplicable {

    ConversionRuleVersion UNASSIGNED = new Unassigned();

    ConversionRuleVersion NOT_APPLICABLE = new NotApplicable();

    static ConversionRuleVersion assigned(String versionId) {
        return new Assigned(versionId);
    }

    static ConversionRuleVersion unassigned() {
        return UNASSIGNED;
    }

    static ConversionRuleVersion notApplicable() {
        return NOT_APPLICABLE;
    }

    /**
     * 已分配的换算规则版本。
     */
    record Assigned(String versionId) implements ConversionRuleVersion {

        public Assigned {
            if (versionId == null || versionId.isBlank()) {
                throw new IllegalArgumentException("已分配的换算规则版本必须带非空标识");
            }
        }
    }

    /**
     * 未分配的换算规则版本。未分配仍然占用身份中的一个状态。
     */
    record Unassigned() implements ConversionRuleVersion {
    }

    /**
     * 不适用的换算规则版本。对应设计中的 NO_CONVERT，不是未分配。
     */
    record NotApplicable() implements ConversionRuleVersion {
    }
}
