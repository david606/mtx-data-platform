package com.mtx.rdp.core.standardization;

/**
 * 一条不可变的标准化身份登记。
 * <pre>
 * 1. 只保存标准化身份和内容摘要，不保存标准值，也不保存批次或 Writer 状态。
 * 2. 本类型不执行标准化，不访问数据库。
 * 3. 登记闭环应使用 {@link #withCanonicalContentDigest}，不要与手工摘要混用在同一条业务路径上。
 * </pre>
 */
public record NormalizationRegistration(NormalizationIdentity identity, ContentDigest contentDigest) {

    public NormalizationRegistration {
        if (identity == null) {
            throw new IllegalArgumentException("标准化登记缺少身份");
        }
        if (contentDigest == null) {
            throw new IllegalArgumentException("标准化登记缺少内容摘要");
        }
    }

    /**
     * 按 v1 规则计算标准化摘要并构造登记记录。
     */
    public static NormalizationRegistration withCanonicalContentDigest(
            NormalizationIdentity identity, NormalizationDigestInput input) {
        if (identity == null) {
            throw new IllegalArgumentException("标准化登记缺少身份");
        }
        if (input == null) {
            throw new IllegalArgumentException("标准化摘要输入不能为空");
        }
        return new NormalizationRegistration(identity, ContentDigestCalculator.normalization(input));
    }
}
