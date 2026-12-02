package com.mtx.rdp.core.standardization;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内的观察身份与标准化身份登记。
 * <pre>
 * 1. 只在当前对象生命周期内有效。进程退出、另一个实例或重启后不能恢复。
 * 2. 同一观察身份只保留一条字段事实；同一标准化身份只保留一条登记。
 * 3. 使用 putIfAbsent 保证先写下的记录胜出，后到者不覆盖。
 * 4. UNMAPPED 与 CONFLICT 不产生标准化身份。MAPPED 可以对应多条标准化身份。
 * 5. 不读取契约快照，不提取或标准化金额，不访问数据库，也不实现事务 A/B 或 Writer。
 * 6. {@link #registerCanonicalObservation} 与 {@link #registerCanonicalNormalization} 只走规范摘要路径。
 *    {@link #registerObservation(FieldFact)} 与 {@link #registerNormalization(NormalizationIdentity, ContentDigest)}
 *    仍接受调用方传入的字节，供容器与边界测试使用，不要在同一条业务路径上与规范入口混用。
 * </pre>
 */
public final class InMemoryIdentityRegistry {

    private static final String REJECT_MISSING_OBSERVATION = "标准化身份缺少已登记的字段事实";

    private static final String REJECT_NOT_MAPPED = "UNMAPPED 与 CONFLICT 不产生标准化身份";

    private final ConcurrentHashMap<ObservationIdentity, FieldFact> observations = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<NormalizationIdentity, NormalizationRegistration> normalizations =
            new ConcurrentHashMap<>();

    /**
     * 按观察身份登记字段事实。
     */
    public ObservationRegisterResult registerObservation(FieldFact fact) {
        if (fact == null) {
            throw new IllegalArgumentException("字段事实不能为空");
        }
        FieldFact existing = observations.putIfAbsent(fact.observationIdentity(), fact);
        if (existing == null) {
            return new ObservationRegisterResult.Accepted(fact);
        }
        if (sameObservationContent(existing, fact)) {
            return new ObservationRegisterResult.Existing(existing);
        }
        return new ObservationRegisterResult.Conflict(existing);
    }

    /**
     * 用 v1 观察摘要构造字段事实并登记。不接收手工摘要字节。
     */
    public ObservationRegisterResult registerCanonicalObservation(
            ObservationIdentity observationIdentity,
            Optional<String> rawText,
            Presence presence,
            FieldExecutionStatus executionStatus,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType,
            String taskId,
            Instant observedAt) {
        FieldFact fact = FieldFact.withCanonicalContentDigest(
                observationIdentity,
                rawText,
                presence,
                executionStatus,
                mappingVersionId,
                conflictDecisionId,
                proposedType,
                taskId,
                observedAt);
        return registerObservation(fact);
    }

    /**
     * 按标准化身份登记内容摘要。要求对应观察事实已经是 MAPPED。
     */
    public NormalizationRegisterResult registerNormalization(
            NormalizationIdentity identity, ContentDigest contentDigest) {
        if (identity == null) {
            throw new IllegalArgumentException("标准化身份不能为空");
        }
        if (contentDigest == null) {
            throw new IllegalArgumentException("内容摘要不能为空");
        }
        FieldFact observation = observations.get(identity.observationIdentity());
        if (observation == null) {
            return new NormalizationRegisterResult.Rejected(REJECT_MISSING_OBSERVATION);
        }
        if (observation.executionStatus() != FieldExecutionStatus.MAPPED) {
            return new NormalizationRegisterResult.Rejected(REJECT_NOT_MAPPED);
        }
        NormalizationRegistration incoming = new NormalizationRegistration(identity, contentDigest);
        NormalizationRegistration existing = normalizations.putIfAbsent(identity, incoming);
        if (existing == null) {
            return new NormalizationRegisterResult.Accepted(incoming);
        }
        if (existing.contentDigest().equals(contentDigest)) {
            return new NormalizationRegisterResult.Existing(existing);
        }
        return new NormalizationRegisterResult.Conflict(existing);
    }

    /**
     * 用 v1 标准化摘要登记。不接收手工摘要字节。
     */
    public NormalizationRegisterResult registerCanonicalNormalization(
            NormalizationIdentity identity, NormalizationDigestInput input) {
        if (input == null) {
            throw new IllegalArgumentException("标准化摘要输入不能为空");
        }
        return registerNormalization(identity, ContentDigestCalculator.normalization(input));
    }

    /**
     * 读取已经登记的字段事实。没有登记时为空。
     */
    public Optional<FieldFact> findObservation(ObservationIdentity identity) {
        if (identity == null) {
            throw new IllegalArgumentException("观察身份不能为空");
        }
        return Optional.ofNullable(observations.get(identity));
    }

    /**
     * 读取已经登记的标准化身份。没有登记时为空。
     */
    public Optional<NormalizationRegistration> findNormalization(NormalizationIdentity identity) {
        if (identity == null) {
            throw new IllegalArgumentException("标准化身份不能为空");
        }
        return Optional.ofNullable(normalizations.get(identity));
    }

    private static boolean sameObservationContent(FieldFact existing, FieldFact incoming) {
        return existing.executionStatus() == incoming.executionStatus()
                && existing.contentDigest().equals(incoming.contentDigest());
    }
}
