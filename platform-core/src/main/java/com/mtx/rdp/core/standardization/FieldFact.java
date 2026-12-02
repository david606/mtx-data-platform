package com.mtx.rdp.core.standardization;

import java.time.Instant;
import java.util.Optional;

/**
 * 一条不可变的字段事实
 * <pre>
 * 1. 保存观察身份、提取字面量、presence、执行状态、映射或冲突引用、内容摘要和追溯元数据。
 * 2. 字面量缺失与空字符串分开：ABSENT/PRESENT_NULL 没有字面量，EMPTY_STRING 的字面量是空字符串。
 * 3. MAPPED 必须引用映射版本并带建议类型；CONFLICT 必须引用冲突决定且建议类型为空。
 * 4. UNMAPPED 不引用映射版本或冲突决定；建议类型可空，用于 ALLOWED_AS_UNIDENTIFIED 保留类型编码。
 * 5. taskId 和 observedAt 只用于追溯，不进入观察身份或标准化身份。
 * 6. 本类型不提取字段、不匹配映射、不标准化，也不访问数据库。
 * 7. 登记闭环应使用 {@link #withCanonicalContentDigest} 生成观察摘要，不要与手工摘要混用在同一条业务路径上。
 * </pre>
 */
public record FieldFact(
        ObservationIdentity observationIdentity,
        Optional<String> rawText,
        Presence presence,
        FieldExecutionStatus executionStatus,
        Optional<String> mappingVersionId,
        Optional<String> conflictDecisionId,
        Optional<String> proposedType,
        ContentDigest contentDigest,
        String taskId,
        Instant observedAt) {

    public FieldFact {
        if (observationIdentity == null) {
            throw new IllegalArgumentException("字段事实缺少观察身份");
        }
        if (rawText == null) {
            throw new IllegalArgumentException("字段事实缺少字面量状态");
        }
        if (presence == null) {
            throw new IllegalArgumentException("字段事实缺少 presence");
        }
        if (executionStatus == null) {
            throw new IllegalArgumentException("字段事实缺少执行状态");
        }
        if (mappingVersionId == null) {
            throw new IllegalArgumentException("字段事实缺少映射版本状态");
        }
        if (conflictDecisionId == null) {
            throw new IllegalArgumentException("字段事实缺少冲突决定状态");
        }
        if (proposedType == null) {
            throw new IllegalArgumentException("字段事实缺少建议类型状态");
        }
        if (contentDigest == null) {
            throw new IllegalArgumentException("字段事实缺少内容摘要");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("字段事实缺少 taskId");
        }
        if (observedAt == null) {
            throw new IllegalArgumentException("字段事实缺少观察时间");
        }
        if (!presence.canFormFieldFact()) {
            throw new IllegalArgumentException("NON_SCALAR 不形成字段事实");
        }
        validateLiteral(presence, rawText);
        requireNonBlankIfPresent(mappingVersionId, "映射版本");
        requireNonBlankIfPresent(conflictDecisionId, "冲突决定");
        requireNonBlankIfPresent(proposedType, "建议类型");
        validateExecutionStatus(executionStatus, mappingVersionId, conflictDecisionId, proposedType);
    }

    /**
     * 记录的本类型不打印字面量，避免日志中出现完整原始值。
     */
    @Override
    public String toString() {
        return "FieldFact[observationIdentity=" + observationIdentity
                + ", rawTextPresent=" + rawText.isPresent()
                + ", presence=" + presence
                + ", executionStatus=" + executionStatus
                + ", mappingVersionId=" + mappingVersionId
                + ", conflictDecisionId=" + conflictDecisionId
                + ", proposedType=" + proposedType
                + ", contentDigest=" + contentDigest
                + ", taskId=" + taskId
                + ", observedAt=" + observedAt + "]";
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

    private static void validateExecutionStatus(
            FieldExecutionStatus executionStatus,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType) {
        switch (executionStatus) {
            case MAPPED -> {
                if (mappingVersionId.isEmpty()) {
                    throw new IllegalArgumentException("MAPPED 必须引用映射版本");
                }
                if (conflictDecisionId.isPresent()) {
                    throw new IllegalArgumentException("MAPPED 不能引用冲突决定");
                }
                if (proposedType.isEmpty()) {
                    throw new IllegalArgumentException("MAPPED 必须带建议类型");
                }
            }
            case UNMAPPED -> {
                if (mappingVersionId.isPresent()) {
                    throw new IllegalArgumentException("UNMAPPED 不能引用映射版本");
                }
                if (conflictDecisionId.isPresent()) {
                    throw new IllegalArgumentException("UNMAPPED 不能引用冲突决定");
                }
            }
            case CONFLICT -> {
                if (mappingVersionId.isPresent()) {
                    throw new IllegalArgumentException("CONFLICT 不能引用映射版本");
                }
                if (conflictDecisionId.isEmpty()) {
                    throw new IllegalArgumentException("CONFLICT 必须引用冲突决定");
                }
                if (proposedType.isPresent()) {
                    throw new IllegalArgumentException("CONFLICT 的建议类型必须为空");
                }
            }
        }
    }

    private static void requireNonBlankIfPresent(Optional<String> value, String name) {
        if (value.isPresent() && value.get().isBlank()) {
            throw new IllegalArgumentException(name + "不能为空白");
        }
    }

    /**
     * 按 v1 规则计算观察摘要并构造字段事实。
     * 身份、执行状态、taskId 和 observedAt 不参与摘要计算。
     */
    public static FieldFact withCanonicalContentDigest(
            ObservationIdentity observationIdentity,
            Optional<String> rawText,
            Presence presence,
            FieldExecutionStatus executionStatus,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType,
            String taskId,
            Instant observedAt) {
        ContentDigest contentDigest = ContentDigestCalculator.observation(
                presence, rawText, mappingVersionId, conflictDecisionId, proposedType);
        return new FieldFact(
                observationIdentity,
                rawText,
                presence,
                executionStatus,
                mappingVersionId,
                conflictDecisionId,
                proposedType,
                contentDigest,
                taskId,
                observedAt);
    }
}
