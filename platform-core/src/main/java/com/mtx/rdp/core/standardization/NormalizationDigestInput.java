package com.mtx.rdp.core.standardization;

import java.util.Optional;

/**
 * 标准化摘要 v1 的内容输入。
 * <pre>
 * 1. 只包含标准值文本。标准字段编码、单位和精度还没有类型，不进入本版本预映像。
 * 2. 标准化身份、taskId 和处理时间不进入。它们是登记键或审计字段。
 * 3. 缺失与空字符串是不同输入。本类型不修剪空白，也不做 Unicode 归一化。
 * </pre>
 */
public record NormalizationDigestInput(Optional<String> standardValueText) {

    public NormalizationDigestInput {
        if (standardValueText == null) {
            throw new IllegalArgumentException("标准值文本状态不能为空");
        }
    }
}
