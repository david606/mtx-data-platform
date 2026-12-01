package com.mtx.rdp.core.ods;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * ODS 摄取身份。
 * <pre>
 * 1. 只由 source_system 和 source_message_id 决定，同一对来源始终得到同一个标识。
 * 2. 不使用 Pipeline 执行 UUID，也不使用 source_event_id。
 * 3. 文本形式是 ods- 加 64 位小写 SHA-256，可直接作为 Doris Stream Load 标签。
 * </pre>
 */
public final class OdsIngestionId {

    private static final Pattern CANONICAL = Pattern.compile("ods-[0-9a-f]{64}");

    private static final String PREFIX = "ods-";

    private static final String DIGEST_ALGORITHM = "SHA-256";

    private OdsIngestionId() {
    }

    public static String fromSource(String sourceSystem, String sourceMessageId) {
        if (sourceSystem == null || sourceMessageId == null) {
            throw new IllegalArgumentException("摄取身份来源不完整");
        }
        String material = sourceSystem + "\n" + sourceMessageId;
        return PREFIX + hex(digest(material.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean matches(String ingestionId) {
        return ingestionId != null && CANONICAL.matcher(ingestionId).matches();
    }

    private static byte[] digest(byte[] value) {
        try {
            return MessageDigest.getInstance(DIGEST_ALGORITHM).digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private static String hex(byte[] digest) {
        StringBuilder text = new StringBuilder(digest.length * 2);
        for (byte item : digest) {
            text.append(Character.forDigit((item >> 4) & 0xf, 16));
            text.append(Character.forDigit(item & 0xf, 16));
        }
        return text.toString();
    }
}
