package com.mtx.rdp.worker.exec;

import java.util.Arrays;

/**
 * 调用方持有的预期长度和 SHA-256。
 * 任务表没有这两列，所以不从任务行读取，也不写入原文表。
 */
public record PayloadDigestExpectation(int length, byte[] sha256) {

    public static final int SHA256_LENGTH = 32;

    public PayloadDigestExpectation {
        if (length < 0) {
            throw new IllegalArgumentException("预期长度不能为负");
        }
        if (sha256 == null || sha256.length != SHA256_LENGTH) {
            throw new IllegalArgumentException("预期 SHA-256 必须是 32 字节");
        }
        sha256 = sha256.clone();
    }

    public boolean matches(int actualLength, byte[] actualSha256) {
        return length == actualLength && Arrays.equals(sha256, actualSha256);
    }

    @Override
    public byte[] sha256() {
        return sha256.clone();
    }
}
