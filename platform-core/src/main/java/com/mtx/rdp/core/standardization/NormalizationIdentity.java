package com.mtx.rdp.core.standardization;

/**
 * 标准化结果的逻辑身份
 * <pre>
 * 1. 由 observationIdentity 加上两个规则版本各自的逻辑状态组成。
 * 2. taskId、taskAttemptId、executionId、processingId 和 parserVersion 不进入身份。
 * 3. 未分配和不适用是不同的状态，不能收成同一个身份。
 * 4. 本类型不分配版本、不执行标准化，也不访问数据库。
 * </pre>
 */
public record NormalizationIdentity(
        ObservationIdentity observationIdentity,
        NormalizationRuleVersion normalizationRuleVersion,
        ConversionRuleVersion conversionRuleVersion) {

    public NormalizationIdentity {
        if (observationIdentity == null) {
            throw new IllegalArgumentException("标准化身份缺少观察身份");
        }
        if (normalizationRuleVersion == null) {
            throw new IllegalArgumentException("标准化身份缺少标准化规则版本状态");
        }
        if (conversionRuleVersion == null) {
            throw new IllegalArgumentException("标准化身份缺少换算规则版本状态");
        }
    }
}
