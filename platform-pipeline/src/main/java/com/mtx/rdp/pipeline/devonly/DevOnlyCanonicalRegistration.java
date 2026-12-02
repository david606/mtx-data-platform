package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.standardization.ConversionRuleVersion;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.InMemoryIdentityRegistry;
import com.mtx.rdp.core.standardization.NormalizationDigestInput;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.NormalizationRuleVersion;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * DEV_ONLY 单字段规范登记。
 * <pre>
 * 1. execute 仍把整段 UTF-8 报文透传为一个字段。JSON 提取和映射由 DevOnlyJsonFieldPass 完成后再调用 registerClassified。
 * 2. 观察与标准化都只走规范摘要入口。
 * 3. UNMAPPED 与 CONFLICT 不登记标准化。观察登记为 Conflict 时不改写已有标准化登记。
 * 4. 标准化身份的两个规则版本固定为未分配。这不是规则选择。
 * 5. 标准值文本就是透传字面量。不是正式标准值。
 * 6. 进程内登记，不是生产链路，也不写数据库。
 * </pre>
 */
public final class DevOnlyCanonicalRegistration {

    private static final String NOT_DEV_ONLY = "只允许 DEV_ONLY 请求";

    private static final String PAYLOAD_REQUIRED = "DEV_ONLY 报文不能为空";

    private static final String PAYLOAD_NOT_UTF8 = "DEV_ONLY 报文不是合法 UTF-8";

    /**
     * 登记这一条夹具字段。
     */
    public DevOnlyRegistrationOutcome execute(DevOnlyRegistrationRequest request, InMemoryIdentityRegistry registry) {
        if (request == null || registry == null) {
            throw new IllegalArgumentException("DEV_ONLY 登记输入不能为空");
        }
        if (!request.devOnly()) {
            return new DevOnlyRegistrationOutcome.Rejected(NOT_DEV_ONLY);
        }
        if (request.rawPayload() == null) {
            return new DevOnlyRegistrationOutcome.Rejected(PAYLOAD_REQUIRED);
        }
        String fieldText;
        try {
            fieldText = decodeUtf8(request.rawPayload());
        } catch (CharacterCodingException exception) {
            return new DevOnlyRegistrationOutcome.Rejected(PAYLOAD_NOT_UTF8);
        }
        Presence presence = fieldText.isEmpty() ? Presence.EMPTY_STRING : Presence.OTHER_TEXT;
        Optional<String> rawText = Optional.of(fieldText);
        ObservationIdentity observationIdentity = new ObservationIdentity(
                request.rawPayloadRef(),
                request.snapshotId(),
                request.contractVersionId(),
                request.fieldPath());
        return registerClassified(
                observationIdentity,
                rawText,
                presence,
                request.executionStatus(),
                request.mappingVersionId(),
                request.conflictDecisionId(),
                request.proposedType(),
                request.taskId(),
                request.observedAt(),
                request.executionStatus() == FieldExecutionStatus.MAPPED,
                registry);
    }

    /**
     * 登记已经提取并分类的字段。标准化值是字面量透传，不是正式标准值。
     */
    DevOnlyRegistrationOutcome registerClassified(
            ObservationIdentity observationIdentity,
            Optional<String> rawText,
            Presence presence,
            FieldExecutionStatus executionStatus,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType,
            String taskId,
            Instant observedAt,
            boolean allowsNormalization,
            InMemoryIdentityRegistry registry) {
        ObservationRegisterResult observation = registry.registerCanonicalObservation(
                observationIdentity,
                rawText,
                presence,
                executionStatus,
                mappingVersionId,
                conflictDecisionId,
                proposedType,
                taskId,
                observedAt);
        String fieldText = rawText.orElse("");
        if (!allowsNormalization
                || executionStatus != FieldExecutionStatus.MAPPED
                || observation instanceof ObservationRegisterResult.Conflict) {
            return new DevOnlyRegistrationOutcome.Completed(fieldText, presence, observation, Optional.empty());
        }
        NormalizationIdentity normalizationIdentity = new NormalizationIdentity(
                observationIdentity,
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.unassigned());
        NormalizationRegisterResult normalization = registry.registerCanonicalNormalization(
                normalizationIdentity, new NormalizationDigestInput(rawText));
        return new DevOnlyRegistrationOutcome.Completed(
                fieldText, presence, observation, Optional.of(normalization));
    }

    private static String decodeUtf8(byte[] rawPayload) throws CharacterCodingException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(rawPayload)).toString();
    }
}
