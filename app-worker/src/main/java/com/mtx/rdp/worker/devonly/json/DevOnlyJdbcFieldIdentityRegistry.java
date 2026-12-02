package com.mtx.rdp.worker.devonly.json;

import com.mtx.rdp.core.standardization.ContentDigest;
import com.mtx.rdp.core.standardization.ContentDigestCalculator;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.FieldFact;
import com.mtx.rdp.core.standardization.NormalizationDigestInput;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.NormalizationRegistration;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import com.mtx.rdp.pipeline.devonly.DevOnlyFieldIdentityRegistry;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonNormalizationWriteResult;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonObservationWriteResult;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskStore;
import java.time.Instant;
import java.util.Optional;

/**
 * 把 {@link DevOnlyJsonTaskStore} 的观察 / 标准化 JDBC 登记适配为 Pipeline 登记端口。
 */
public final class DevOnlyJdbcFieldIdentityRegistry implements DevOnlyFieldIdentityRegistry {

    private final DevOnlyJsonTaskStore store;

    private final String taskId;

    public DevOnlyJdbcFieldIdentityRegistry(DevOnlyJsonTaskStore store, String taskId) {
        if (store == null) {
            throw new IllegalArgumentException("任务存储不能为空");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        this.store = store;
        this.taskId = taskId;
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
            String observationTaskId,
            Instant observedAt) {
        if (!taskId.equals(observationTaskId)) {
            throw new IllegalArgumentException("观察登记 taskId 与执行任务不一致");
        }
        FieldFact fact = FieldFact.withCanonicalContentDigest(
                observationIdentity,
                rawText,
                presence,
                executionStatus,
                mappingVersionId,
                conflictDecisionId,
                proposedType,
                observationTaskId,
                observedAt);
        DevOnlyJsonObservationWriteResult result = store.registerObservation(fact);
        return switch (result) {
            case DevOnlyJsonObservationWriteResult.Inserted ignored -> new ObservationRegisterResult.Accepted(fact);
            case DevOnlyJsonObservationWriteResult.Existing ignored -> new ObservationRegisterResult.Existing(fact);
            case DevOnlyJsonObservationWriteResult.Conflict ignored -> new ObservationRegisterResult.Conflict(fact);
            case DevOnlyJsonObservationWriteResult.DefiniteFailure failure ->
                    throw new DevOnlyJsonJdbcPersistenceException(failure.reason(), failure.connectionReusable(), false);
        };
    }

    @Override
    public NormalizationRegisterResult registerCanonicalNormalization(
            NormalizationIdentity identity, NormalizationDigestInput input) {
        ContentDigest digest = ContentDigestCalculator.normalization(input);
        DevOnlyJsonNormalizationWriteResult result = store.registerNormalization(identity, digest, taskId);
        NormalizationRegistration registration = new NormalizationRegistration(identity, digest);
        return switch (result) {
            case DevOnlyJsonNormalizationWriteResult.Inserted ignored ->
                    new NormalizationRegisterResult.Accepted(registration);
            case DevOnlyJsonNormalizationWriteResult.Existing ignored ->
                    new NormalizationRegisterResult.Existing(registration);
            case DevOnlyJsonNormalizationWriteResult.Conflict ignored ->
                    new NormalizationRegisterResult.Conflict(registration);
            case DevOnlyJsonNormalizationWriteResult.Rejected rejected ->
                    new NormalizationRegisterResult.Rejected(rejected.reason());
            case DevOnlyJsonNormalizationWriteResult.DefiniteFailure failure ->
                    throw new DevOnlyJsonJdbcPersistenceException(failure.reason(), failure.connectionReusable(), false);
        };
    }
}