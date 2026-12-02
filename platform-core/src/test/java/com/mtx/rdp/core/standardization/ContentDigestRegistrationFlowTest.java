package com.mtx.rdp.core.standardization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ContentDigestRegistrationFlowTest {

    private static final RawPayloadRef RAW_REF =
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    @Test
    void fieldFactCreationUsesCanonicalObservationDigest() {
        FieldFact fact = mappedField("task-1");

        assertEquals(ContentDigestCalculator.observation(fact), fact.contentDigest());
        assertEquals(ContentDigestCalculator.DIGEST_LENGTH, fact.contentDigest().value().length);
    }

    @Test
    void normalizationRegistrationUsesCanonicalNormalizationDigest() {
        NormalizationIdentity identity = normalizationIdentity();
        NormalizationDigestInput input = new NormalizationDigestInput(Optional.of("88.50"));

        NormalizationRegistration registration = NormalizationRegistration.withCanonicalContentDigest(identity, input);

        assertEquals(ContentDigestCalculator.normalization(input), registration.contentDigest());
    }

    @Test
    void canonicalFlowReusesExistingObservationAndNormalization() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");
        NormalizationIdentity normalizationIdentity = normalization(observation);

        ObservationRegisterResult firstObservation = registry.registerCanonicalObservation(
                observation,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT.ORD.ORIGINAL"),
                "task-1",
                OBSERVED_AT);
        ObservationRegisterResult retryObservation = registry.registerCanonicalObservation(
                observation,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT.ORD.ORIGINAL"),
                "task-2",
                OBSERVED_AT);

        FieldFact winner = assertInstanceOf(ObservationRegisterResult.Accepted.class, firstObservation).registered();
        ObservationRegisterResult.Existing existingObservation =
                assertInstanceOf(ObservationRegisterResult.Existing.class, retryObservation);
        assertSame(winner, existingObservation.registered());
        assertEquals("task-1", existingObservation.registered().taskId());

        NormalizationDigestInput input = new NormalizationDigestInput(Optional.of("88.50"));
        NormalizationRegisterResult firstNormalization =
                registry.registerCanonicalNormalization(normalizationIdentity, input);
        NormalizationRegisterResult retryNormalization =
                registry.registerCanonicalNormalization(normalizationIdentity, input);

        NormalizationRegistration accepted =
                assertInstanceOf(NormalizationRegisterResult.Accepted.class, firstNormalization).registered();
        NormalizationRegisterResult.Existing existingNormalization =
                assertInstanceOf(NormalizationRegisterResult.Existing.class, retryNormalization);
        assertSame(accepted, existingNormalization.registered());
    }

    @Test
    void canonicalFlowConflictsOnDifferentContent() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");
        NormalizationIdentity normalizationIdentity = normalization(observation);

        registry.registerCanonicalObservation(
                observation,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT.ORD.ORIGINAL"),
                "task-1",
                OBSERVED_AT);
        ObservationRegisterResult observationConflict = registry.registerCanonicalObservation(
                observation,
                Optional.of("99.00"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT.ORD.ORIGINAL"),
                "task-2",
                OBSERVED_AT);
        assertInstanceOf(ObservationRegisterResult.Conflict.class, observationConflict);

        NormalizationDigestInput baseline = new NormalizationDigestInput(Optional.of("88.50"));
        registry.registerCanonicalNormalization(normalizationIdentity, baseline);
        NormalizationRegisterResult normalizationConflict = registry.registerCanonicalNormalization(
                normalizationIdentity, new NormalizationDigestInput(Optional.of("99.00")));
        NormalizationRegisterResult.Conflict conflict =
                assertInstanceOf(NormalizationRegisterResult.Conflict.class, normalizationConflict);
        assertNotEquals(
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("99.00"))),
                conflict.registered().contentDigest());
        assertEquals(
                ContentDigestCalculator.normalization(baseline),
                conflict.registered().contentDigest());
    }

    @Test
    void canonicalNormalizationRejectsUnmappedObservation() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");
        registry.registerCanonicalObservation(
                observation,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.UNMAPPED,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                "task-1",
                OBSERVED_AT);

        NormalizationRegisterResult result = registry.registerCanonicalNormalization(
                normalization(observation), new NormalizationDigestInput(Optional.of("88.50")));

        assertInstanceOf(NormalizationRegisterResult.Rejected.class, result);
    }

    private static ObservationIdentity identity(String fieldPath) {
        return new ObservationIdentity(RAW_REF, "snap-1", InternalContractVersionId.of("cv-1"), fieldPath);
    }

    private static NormalizationIdentity normalization(ObservationIdentity observation) {
        return new NormalizationIdentity(
                observation, NormalizationRuleVersion.unassigned(), ConversionRuleVersion.unassigned());
    }

    private static NormalizationIdentity normalizationIdentity() {
        return normalization(identity("/orderAmount"));
    }

    private static FieldFact mappedField(String taskId) {
        return FieldFact.withCanonicalContentDigest(
                identity("/orderAmount"),
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT.ORD.ORIGINAL"),
                taskId,
                OBSERVED_AT);
    }
}