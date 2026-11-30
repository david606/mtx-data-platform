package com.mtx.rdp.worker.exec;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 读回正文的 SHA-256。只对已经得到的字节计算，不访问数据库。
 */
final class PayloadSha256 {

    private static final String ALGORITHM = "SHA-256";

    private PayloadSha256() {
    }

    static byte[] digest(byte[] payload) {
        try {
            return MessageDigest.getInstance(ALGORITHM).digest(payload);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
