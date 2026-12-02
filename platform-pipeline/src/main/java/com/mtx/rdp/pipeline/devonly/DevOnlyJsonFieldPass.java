package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.InMemoryIdentityRegistry;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.Presence;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * DEV_ONLY 单字段 JSON 提取、映射和规范登记。
 * <pre>
 * 1. 只读取原始报文字节。不回写，也不用重新序列化的 JSON 替换原文。
 * 2. 一次只提取一个点分对象路径。不读取数组下标。
 * 3. MAPPED 只来自唯一匹配的映射。未匹配是 UNMAPPED。同一路径多条映射是 CONFLICT，不挑选其中一条。
 * 4. 字段不存在时即使配置了映射也是 UNMAPPED。
 * 5. 对象、数组和布尔值不登记为标量字段事实。
 * 6. 标准化值是提取字面量的透传。不做金额换算。这不是生产 Pipeline。
 * </pre>
 */
public final class DevOnlyJsonFieldPass {

    static final String CONFLICT_DECISION_ID = "dev-only-mapping-conflict";

    private static final String NOT_DEV_ONLY = "只允许 DEV_ONLY 请求";

    private static final String PAYLOAD_REQUIRED = "DEV_ONLY 报文不能为空";

    private static final String INVALID_JSON = "DEV_ONLY 报文不是合法 JSON";

    private static final String PAYLOAD_NOT_UTF8 = "DEV_ONLY 报文不是合法 UTF-8";

    private static final String ROOT_MUST_BE_OBJECT = "DEV_ONLY 只从 JSON 对象提取字段";

    private static final String INVALID_PATH = "DEV_ONLY 字段路径不合法";

    private static final String VALUE_BOOLEAN = "BOOLEAN";

    private static final String VALUE_OBJECT = "OBJECT";

    private static final String VALUE_ARRAY = "ARRAY";

    private final DevOnlyCanonicalRegistration registration = new DevOnlyCanonicalRegistration();

    /**
     * 解析、提取、映射并登记这一条字段。
     */
    public DevOnlyJsonFieldOutcome execute(DevOnlyJsonFieldRequest request, DevOnlyFieldIdentityRegistry registry) {
        if (request == null || registry == null) {
            throw new IllegalArgumentException("DEV_ONLY JSON 输入不能为空");
        }
        if (!request.devOnly()) {
            return new DevOnlyJsonFieldOutcome.Rejected(NOT_DEV_ONLY);
        }
        byte[] rawPayload = request.rawPayload();
        if (rawPayload == null) {
            return new DevOnlyJsonFieldOutcome.Rejected(PAYLOAD_REQUIRED);
        }
        if (!legalPath(request.fieldPath())) {
            return new DevOnlyJsonFieldOutcome.Rejected(INVALID_PATH);
        }
        String document;
        try {
            document = decodeUtf8(rawPayload);
        } catch (CharacterCodingException exception) {
            return new DevOnlyJsonFieldOutcome.Rejected(PAYLOAD_NOT_UTF8);
        }
        DevOnlyJsonValue root;
        try {
            root = DevOnlyJsonReader.read(document);
        } catch (DevOnlyJsonReader.DevOnlyJsonException exception) {
            return new DevOnlyJsonFieldOutcome.Rejected(INVALID_JSON);
        }
        if (!(root instanceof DevOnlyJsonValue.ObjectValue)) {
            return new DevOnlyJsonFieldOutcome.Rejected(ROOT_MUST_BE_OBJECT);
        }
        DevOnlyJsonValue value = locate((DevOnlyJsonValue.ObjectValue) root, request.fieldPath());
        if (value == null) {
            return register(request, registry, Presence.ABSENT, Optional.empty(), unmatched());
        }
        if (value instanceof DevOnlyJsonValue.NullValue) {
            return register(request, registry, Presence.PRESENT_NULL, Optional.empty(), match(request));
        }
        if (value instanceof DevOnlyJsonValue.Text text) {
            Presence presence = text.value().isEmpty() ? Presence.EMPTY_STRING : Presence.OTHER_TEXT;
            return register(request, registry, presence, Optional.of(text.value()), match(request));
        }
        if (value instanceof DevOnlyJsonValue.NumberValue number) {
            boolean zero = number.number().compareTo(BigDecimal.ZERO) == 0;
            Presence presence = zero ? Presence.NUMERIC_ZERO : Presence.NUMERIC_TEXT;
            return register(request, registry, presence, Optional.of(number.literal()), match(request));
        }
        if (value instanceof DevOnlyJsonValue.BooleanValue) {
            return new DevOnlyJsonFieldOutcome.NotScalar(VALUE_BOOLEAN);
        }
        if (value instanceof DevOnlyJsonValue.ObjectValue) {
            return new DevOnlyJsonFieldOutcome.NotScalar(VALUE_OBJECT);
        }
        if (value instanceof DevOnlyJsonValue.ArrayValue) {
            return new DevOnlyJsonFieldOutcome.NotScalar(VALUE_ARRAY);
        }
        return new DevOnlyJsonFieldOutcome.NotScalar("UNSUPPORTED");
    }

    private DevOnlyJsonFieldOutcome register(
            DevOnlyJsonFieldRequest request,
            DevOnlyFieldIdentityRegistry registry,
            Presence presence,
            Optional<String> literal,
            Classification classification) {
        ObservationIdentity identity = new ObservationIdentity(
                request.rawPayloadRef(),
                request.snapshotId(),
                request.contractVersionId(),
                request.fieldPath());
        DevOnlyRegistrationOutcome registered = registration.registerClassified(
                identity,
                literal,
                presence,
                classification.status(),
                classification.mappingVersionId(),
                classification.conflictDecisionId(),
                classification.proposedType(),
                request.taskId(),
                request.observedAt(),
                classification.allowsNormalization(),
                registry);
        if (!(registered instanceof DevOnlyRegistrationOutcome.Completed completed)) {
            return new DevOnlyJsonFieldOutcome.Rejected("DEV_ONLY 字段没有完成登记");
        }
        return new DevOnlyJsonFieldOutcome.Registered(
                presence,
                literal,
                classification.status(),
                completed.observation(),
                completed.normalization(),
                DevOnlyJsonFieldOutcome.PASSTHROUGH_NOTE);
    }

    private static Classification match(DevOnlyJsonFieldRequest request) {
        List<DevOnlyFieldMapping> matched = new ArrayList<>();
        for (DevOnlyFieldMapping mapping : request.mappings()) {
            if (mapping == null) {
                throw new IllegalArgumentException("映射配置不能包含空项");
            }
            if (request.fieldPath().equals(mapping.sourceFieldPath())) {
                matched.add(mapping);
            }
        }
        if (matched.isEmpty()) {
            return unmatched();
        }
        if (matched.size() > 1) {
            return new Classification(
                    FieldExecutionStatus.CONFLICT,
                    Optional.empty(),
                    Optional.of(CONFLICT_DECISION_ID),
                    Optional.empty(),
                    false);
        }
        DevOnlyFieldMapping mapping = matched.get(0);
        return new Classification(
                FieldExecutionStatus.MAPPED,
                Optional.of(mapping.mappingVersionId()),
                Optional.empty(),
                Optional.of(mapping.proposedType()),
                mapping.allowsNormalization());
    }

    private static Classification unmatched() {
        return new Classification(
                FieldExecutionStatus.UNMAPPED,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                false);
    }

    private static DevOnlyJsonValue locate(DevOnlyJsonValue.ObjectValue root, String fieldPath) {
        DevOnlyJsonValue current = root;
        for (String segment : fieldPath.split("\\.", -1)) {
            if (!(current instanceof DevOnlyJsonValue.ObjectValue object) || !object.fields().containsKey(segment)) {
                return null;
            }
            current = object.fields().get(segment);
        }
        return current;
    }

    private static String decodeUtf8(byte[] rawPayload) throws CharacterCodingException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(rawPayload)).toString();
    }

    private static boolean legalPath(String fieldPath) {
        if (fieldPath == null || fieldPath.isBlank() || fieldPath.startsWith(".") || fieldPath.endsWith(".")) {
            return false;
        }
        return !fieldPath.contains("..");
    }

    private record Classification(
            FieldExecutionStatus status,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType,
            boolean allowsNormalization) {
    }
}
