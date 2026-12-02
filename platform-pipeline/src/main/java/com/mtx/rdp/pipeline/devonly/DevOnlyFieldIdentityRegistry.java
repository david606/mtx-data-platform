package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.NormalizationDigestInput;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.time.Instant;
import java.util.Optional;

/**
 * DEV_ONLY 字段观察与标准化登记边界。进程内与 JDBC 实现各自适配，Pipeline 不依赖 JDBC。
 */
public interface DevOnlyFieldIdentityRegistry {

    ObservationRegisterResult registerCanonicalObservation(
            ObservationIdentity observationIdentity,
            Optional<String> rawText,
            Presence presence,
            FieldExecutionStatus executionStatus,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType,
            String taskId,
            Instant observedAt);

    NormalizationRegisterResult registerCanonicalNormalization(
            NormalizationIdentity identity, NormalizationDigestInput input);
}