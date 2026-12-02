package com.mtx.rdp.core.standardization;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;

/**
 * 字段事实与标准化登记的 v1 摘要计算。
 * <pre>
 * 1. 算法是 SHA-256。观察域标签是 {@code rdp.field-fact-digest.v1}，标准化域标签是 {@code rdp.normalization-digest.v1}。
 * 2. 预映像使用 UTF-8、4 字节大端长度和固定字段顺序。不使用 Map 迭代顺序、对象 toString 或 JSON。
 * 3. 不对原文做 Unicode 归一化，不修剪空白，不把数字文本解析成数值。
 * 4. 摘要字节相同只表示两段输出字节相同。它不是预映像绝对相同的数学证明，本类也不识别哈希碰撞。
 * 5. 升级字段范围或编码必须使用新的域标签和新方法。不得改写本类 v1 预映像的含义。
 * </pre>
 */
public final class ContentDigestCalculator {

    public static final String ALGORITHM_ID = "SHA-256";

    public static final int DIGEST_LENGTH = 32;

    public static final String OBSERVATION_DOMAIN_V1 = "rdp.field-fact-digest.v1";

    public static final String NORMALIZATION_DOMAIN_V1 = "rdp.normalization-digest.v1";

    private static final int OPTIONAL_ABSENT = 0;

    private static final int OPTIONAL_PRESENT = 1;

    private ContentDigestCalculator() {
    }

    /**
     * 按字段事实中的内容字段计算观察摘要。
     * 不读取身份、执行状态、已有摘要、taskId 和 observedAt。
     */
    public static ContentDigest observation(FieldFact fact) {
        if (fact == null) {
            throw new IllegalArgumentException("字段事实不能为空");
        }
        return observation(
                fact.presence(),
                fact.rawText(),
                fact.mappingVersionId(),
                fact.conflictDecisionId(),
                fact.proposedType());
    }

    /**
     * 计算观察摘要。
     * 顺序固定为：域标签、presence、字面量、映射版本、冲突决定、建议类型。
     */
    public static ContentDigest observation(
            Presence presence,
            Optional<String> rawText,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType) {
        validateObservation(presence, rawText, mappingVersionId, conflictDecisionId, proposedType);
        ByteArrayOutputStream preimage = new ByteArrayOutputStream();
        writeUtf8(preimage, OBSERVATION_DOMAIN_V1);
        writeUtf8(preimage, presence.name());
        writeOptionalUtf8(preimage, rawText);
        writeOptionalUtf8(preimage, mappingVersionId);
        writeOptionalUtf8(preimage, conflictDecisionId);
        writeOptionalUtf8(preimage, proposedType);
        return sha256(preimage.toByteArray());
    }

    /**
     * 计算标准化摘要。
     * 顺序固定为：域标签、标准值文本。不读取标准化身份。
     */
    public static ContentDigest normalization(NormalizationDigestInput input) {
        if (input == null) {
            throw new IllegalArgumentException("标准化摘要输入不能为空");
        }
        ByteArrayOutputStream preimage = new ByteArrayOutputStream();
        writeUtf8(preimage, NORMALIZATION_DOMAIN_V1);
        writeOptionalUtf8(preimage, input.standardValueText());
        return sha256(preimage.toByteArray());
    }

    private static void validateObservation(
            Presence presence,
            Optional<String> rawText,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType) {
        if (presence == null) {
            throw new IllegalArgumentException("观察摘要缺少 presence");
        }
        if (!presence.canFormFieldFact()) {
            throw new IllegalArgumentException("NON_SCALAR 不形成字段事实");
        }
        if (rawText == null || mappingVersionId == null || conflictDecisionId == null || proposedType == null) {
            throw new IllegalArgumentException("观察摘要的可选字段不能用 null 表示缺失");
        }
        validateLiteral(presence, rawText);
        requireNonBlankIfPresent(mappingVersionId, "映射版本");
        requireNonBlankIfPresent(conflictDecisionId, "冲突决定");
        requireNonBlankIfPresent(proposedType, "建议类型");
    }

    private static void validateLiteral(Presence presence, Optional<String> rawText) {
        switch (presence) {
            case ABSENT, PRESENT_NULL -> {
                if (rawText.isPresent()) {
                    throw new IllegalArgumentException(presence + " 不能带字面量");
                }
            }
            case EMPTY_STRING -> {
                if (rawText.isEmpty() || !rawText.get().isEmpty()) {
                    throw new IllegalArgumentException("EMPTY_STRING 的字面量必须是空字符串");
                }
            }
            case NUMERIC_ZERO, NUMERIC_TEXT, OTHER_TEXT -> {
                if (rawText.isEmpty() || rawText.get().isEmpty()) {
                    throw new IllegalArgumentException(presence + " 必须带非空字面量");
                }
            }
            case NON_SCALAR -> throw new IllegalArgumentException("NON_SCALAR 不形成字段事实");
        }
    }

    private static void requireNonBlankIfPresent(Optional<String> value, String name) {
        if (value.isPresent() && value.get().isBlank()) {
            throw new IllegalArgumentException(name + "不能为空白");
        }
    }

    private static void writeOptionalUtf8(ByteArrayOutputStream preimage, Optional<String> value) {
        if (value.isEmpty()) {
            preimage.write(OPTIONAL_ABSENT);
            return;
        }
        preimage.write(OPTIONAL_PRESENT);
        writeUtf8(preimage, value.get());
    }

    private static void writeUtf8(ByteArrayOutputStream preimage, String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        ByteBuffer encoded = ByteBuffer.allocate(Integer.BYTES + utf8.length).order(ByteOrder.BIG_ENDIAN);
        encoded.putInt(utf8.length);
        encoded.put(utf8);
        preimage.writeBytes(encoded.array());
    }

    private static ContentDigest sha256(byte[] preimage) {
        try {
            MessageDigest digest = MessageDigest.getInstance(ALGORITHM_ID);
            byte[] hashed = digest.digest(preimage);
            if (hashed.length != DIGEST_LENGTH) {
                throw new IllegalStateException("SHA-256 输出长度必须是 32 字节");
            }
            return new ContentDigest(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JDK 必须提供 SHA-256", ex);
        }
    }
}
