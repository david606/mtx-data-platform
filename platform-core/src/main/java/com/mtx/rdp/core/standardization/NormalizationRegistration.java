package com.mtx.rdp.core.standardization;

/**
 * 一条不可变的标准化身份登记。
 * <pre>
 * 1. 只保存标准化身份和内容摘要，不保存标准值，也不保存批次或 Writer 状态。
 * 2. 本类型不执行标准化，不访问数据库。
 * </pre>
 */
public record NormalizationRegistration(
        NormalizationIdentity identity,
        ContentDigest contentDigest) {

    public NormalizationRegistration {
        if (identity == null) {
            throw new IllegalArgumentException("标准化登记缺少身份");
        }
        if (contentDigest == null) {
            throw new IllegalArgumentException("标准化登记缺少内容摘要");
        }
    }
}
