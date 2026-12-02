package com.mtx.rdp.core.standardization;

import java.util.Arrays;

/**
 * 字段事实的内容摘要
 * <pre>
 * 1. 只保存摘要字节，不保存原始字面量，也不能从摘要还原字面量。
 * 2. 容器仍接受任意非空字节，不把 32 字节写成类型不变量。规范计算由 ContentDigestCalculator 完成。
 * 3. 字节相等不是预映像绝对相等的证明。本类型不识别哈希碰撞。
 * 4. 构造和读取都复制字节，调用方不能改写内部摘要。
 * </pre>
 */
public final class ContentDigest {

    private final byte[] value;

    public ContentDigest(byte[] value) {
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException("内容摘要不能为空");
        }
        this.value = value.clone();
    }

    /**
     * 每次返回独立副本。
     */
    public byte[] value() {
        return value.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ContentDigest digest && Arrays.equals(value, digest.value);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(value);
    }

    /**
     * 只显示长度，不显示摘要字节。
     */
    @Override
    public String toString() {
        return "ContentDigest[length=" + value.length + "]";
    }
}
