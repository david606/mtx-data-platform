package com.mtx.rdp.writer.doris;

import com.mtx.rdp.core.pipeline.TransformedPayload;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * 一条可写入 Doris 的 Pipeline 结果。
 * <pre>
 * 1. 只保存执行标识、来源、结构化文本的字节长度和 SHA-256，以及接受时间。
 * 2. 不保存 rawPayload，也不保存 structuredText 正文。
 *    ADR-0005 不允许 Doris 承担原始报文正文。当前转换结果的文本就是原文 UTF-8。
 * 3. 摘要在发起 Stream Load 之前计算。计算失败则不形成记录。
 * </pre>
 */
public record DorisStructuredRecord(
    String executionId,
    String sourceName,
    long structuredTextByteLength,
    String structuredTextSha256,
    Instant acceptedAt) {

    static final int MAX_EXECUTION_ID_LENGTH = 64;

    static final int MAX_SOURCE_NAME_LENGTH = 128;

    static final int MAX_STRUCTURED_TEXT_BYTES = 1_048_576;

    private static final Pattern EXECUTION_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private static final String DIGEST_ALGORITHM = "SHA-256";

    public DorisStructuredRecord {
        if (executionId == null || !EXECUTION_ID.matcher(executionId).matches()) {
            throw new IllegalArgumentException("执行标识无效");
        }
        if (sourceName == null || sourceName.isBlank() || sourceName.length() > MAX_SOURCE_NAME_LENGTH) {
            throw new IllegalArgumentException("来源名称无效");
        }
        if (structuredTextByteLength < 1 || structuredTextByteLength > MAX_STRUCTURED_TEXT_BYTES) {
            throw new IllegalArgumentException("结构化文本长度无效");
        }
        if (structuredTextSha256 == null || !SHA256.matcher(structuredTextSha256).matches()) {
            throw new IllegalArgumentException("结构化文本摘要无效");
        }
        if (acceptedAt == null) {
            throw new IllegalArgumentException("接受时间不能为空");
        }
    }

    public static DorisStructuredRecord fromPayload(String executionId, TransformedPayload payload, Instant acceptedAt) {
        if (payload == null) {
            throw new IllegalArgumentException("转换结果不能为空");
        }
        byte[] text = payload.structuredText().getBytes(StandardCharsets.UTF_8);
        return new DorisStructuredRecord(executionId, payload.sourceName(), text.length, sha256(text), acceptedAt);
    }

    private static String sha256(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance(DIGEST_ALGORITHM).digest(value);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                hex.append(Character.forDigit((item >> 4) & 0xf, 16));
                hex.append(Character.forDigit(item & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
