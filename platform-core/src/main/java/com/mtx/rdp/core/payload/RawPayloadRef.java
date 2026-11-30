package com.mtx.rdp.core.payload;

import java.nio.ByteBuffer;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 一次原文保存的 UUIDv4 引用。
 * <pre>
 * 1. 文本是 {@link UUID#toString()} 的 36 字符小写形式。
 * 2. 16 字节按大端排列：下标 0 到 7 是 mostSigBits，下标 8 到 15 是 leastSigBits。
 * 3. 长度不是 16，或版本不是 4，都不能当成引用。不补零，不截断。
 * </pre>
 */
public final class RawPayloadRef {

    private static final int ENCODED_LENGTH = 16;

    private static final int UUID_VERSION = 4;

    private static final Pattern CANONICAL = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final UUID value;

    private RawPayloadRef(UUID value) {
        if (value == null || value.version() != UUID_VERSION) {
            throw new IllegalArgumentException("原文引用必须是 UUIDv4");
        }
        this.value = value;
    }

    public static RawPayloadRef generate() {
        return new RawPayloadRef(UUID.randomUUID());
    }

    public static RawPayloadRef parse(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("原文引用文本不能为空");
        }
        if (!CANONICAL.matcher(text).matches()) {
            throw new IllegalArgumentException("原文引用文本不是规范的小写 UUIDv4");
        }
        UUID parsed = UUID.fromString(text);
        if (!text.equals(parsed.toString())) {
            throw new IllegalArgumentException("原文引用文本不是规范的小写 UUIDv4");
        }
        return new RawPayloadRef(parsed);
    }

    public static RawPayloadRef fromBytes(byte[] encoded) {
        if (encoded == null || encoded.length != ENCODED_LENGTH) {
            throw new IllegalArgumentException("原文引用必须恰好是 16 字节");
        }
        ByteBuffer buffer = ByteBuffer.wrap(encoded);
        return new RawPayloadRef(new UUID(buffer.getLong(), buffer.getLong()));
    }

    public UUID value() {
        return value;
    }

    public String text() {
        return value.toString();
    }

    public byte[] toBytes() {
        byte[] encoded = new byte[ENCODED_LENGTH];
        ByteBuffer buffer = ByteBuffer.wrap(encoded);
        buffer.putLong(value.getMostSignificantBits());
        buffer.putLong(value.getLeastSignificantBits());
        return encoded;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RawPayloadRef ref && value.equals(ref.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return text();
    }
}
