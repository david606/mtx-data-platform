package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.InMemoryIdentityRegistry;
import com.mtx.rdp.core.standardization.NormalizationDigestInput;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.time.Instant;
import java.util.Optional;

/**
 * 把进程内 {@link InMemoryIdentityRegistry} 适配为 Pipeline 登记端口。
 */
public final class InMemoryDevOnlyFieldIdentityRegistry implements DevOnlyFieldIdentityRegistry {

    private final InMemoryIdentityRegistry registry;

    public static DevOnlyFieldIdentityRegistry of(InMemoryIdentityRegistry registry) {
        return new InMemoryDevOnlyFieldIdentityRegistry(registry);
    }

    public InMemoryDevOnlyFieldIdentityRegistry(InMemoryIdentityRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("登记器不能为空");
        }
        this.registry = registry;
    }

    @Override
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
        return registry.registerCanonicalObservation(
                observationIdentity,
                rawText,
                presence,
                executionStatus,
                mappingVersionId,
                conflictDecisionId,
                proposedType,
                taskId,
                observedAt);
    }

    @Override
    public NormalizationRegisterResult registerCanonicalNormalization(
            NormalizationIdentity identity, NormalizationDigestInput input) {
        return registry.registerCanonicalNormalization(identity, input);
    }
}