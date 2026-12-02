package com.mtx.rdp.pipeline.devonly;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.standardization.ContentDigestCalculator;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.NormalizationDigestInput;
import com.mtx.rdp.core.standardization.InMemoryIdentityRegistry;
import com.mtx.rdp.core.standardization.ConversionRuleVersion;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRuleVersion;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DevOnlyCanonicalRegistrationTest {

    private static final RawPayloadRef RAW_REF =
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    private final DevOnlyCanonicalRegistration registration = new DevOnlyCanonicalRegistration();

    @Test
    void mappedPayloadRegistersObservationAndNormalization() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyRegistrationOutcome.Completed completed = completed(
                registration.execute(request("88.50", FieldExecutionStatus.MAPPED, "task-1"), new InMemoryDevOnlyFieldIdentityRegistry(registry)));

        assertEquals("88.50", completed.fieldText());
        assertEquals(Presence.OTHER_TEXT, completed.presence());
        ObservationRegisterResult.Accepted observation =
                assertInstanceOf(ObservationRegisterResult.Accepted.class, completed.observation());
        assertEquals(32, observation.registered().contentDigest().value().length);
        assertInstanceOf(NormalizationRegisterResult.Accepted.class, completed.normalization().orElseThrow());
        assertTrue(registry.findNormalization(normalizationIdentity()).isPresent());
    }

    @Test
    void samePayloadIsIdempotent() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        DevOnlyRegistrationRequest request = request("88.50", FieldExecutionStatus.MAPPED, "task-1");

        DevOnlyRegistrationOutcome.Completed first = completed(registration.execute(request, new InMemoryDevOnlyFieldIdentityRegistry(registry)));
        DevOnlyRegistrationOutcome.Completed second = completed(registration.execute(
                request("88.50", FieldExecutionStatus.MAPPED, "task-2"), new InMemoryDevOnlyFieldIdentityRegistry(registry)));

        ObservationRegisterResult.Existing observation =
                assertInstanceOf(ObservationRegisterResult.Existing.class, second.observation());
        NormalizationRegisterResult.Existing normalization =
                assertInstanceOf(NormalizationRegisterResult.Existing.class, second.normalization().orElseThrow());
        assertSame(
                assertInstanceOf(ObservationRegisterResult.Accepted.class, first.observation()).registered(),
                observation.registered());
        assertSame(
                assertInstanceOf(NormalizationRegisterResult.Accepted.class, first.normalization().orElseThrow())
                        .registered(),
                normalization.registered());
    }

    @Test
    void changedPayloadConflictsAndKeepsFirstNormalization() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        registration.execute(request("88.50", FieldExecutionStatus.MAPPED, "task-1"), new InMemoryDevOnlyFieldIdentityRegistry(registry));

        DevOnlyRegistrationOutcome.Completed conflict = completed(
                registration.execute(request("99.00", FieldExecutionStatus.MAPPED, "task-2"), new InMemoryDevOnlyFieldIdentityRegistry(registry)));

        assertInstanceOf(ObservationRegisterResult.Conflict.class, conflict.observation());
        assertTrue(conflict.normalization().isEmpty());
        assertEquals(
                "88.50",
                registry.findObservation(normalizationIdentity().observationIdentity()).orElseThrow().rawText().orElseThrow());
        assertEquals(
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("88.50"))),
                registry.findNormalization(normalizationIdentity()).orElseThrow().contentDigest());
    }

    @Test
    void requestKeepsPayloadWhenCallerMutatesInput() {
        byte[] input = "88.50".getBytes(StandardCharsets.UTF_8);
        DevOnlyRegistrationRequest request = request(input, FieldExecutionStatus.MAPPED, "task-1");
        byte[] captured = request.rawPayload();

        input[0] = '9';

        assertArrayEquals(captured, request.rawPayload());
    }

    @Test
    void requestKeepsPayloadWhenCallerMutatesReturnedBytes() {
        DevOnlyRegistrationRequest request = request(
                "88.50".getBytes(StandardCharsets.UTF_8), FieldExecutionStatus.MAPPED, "task-1");
        byte[] returned = request.rawPayload();
        byte[] captured = request.rawPayload();

        returned[0] = '9';

        assertArrayEquals(captured, request.rawPayload());
    }

    @Test
    void unmappedPayloadDoesNotRegisterNormalization() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyRegistrationOutcome.Completed completed = completed(registration.execute(
                request("88.50", FieldExecutionStatus.UNMAPPED, "task-1"), new InMemoryDevOnlyFieldIdentityRegistry(registry)));

        assertInstanceOf(ObservationRegisterResult.Accepted.class, completed.observation());
        assertTrue(completed.normalization().isEmpty());
        assertTrue(registry.findNormalization(normalizationIdentity()).isEmpty());
    }

    private static DevOnlyRegistrationOutcome.Completed completed(DevOnlyRegistrationOutcome outcome) {
        return assertInstanceOf(DevOnlyRegistrationOutcome.Completed.class, outcome);
    }

    private static NormalizationIdentity normalizationIdentity() {
        return new NormalizationIdentity(
                new ObservationIdentity(
                        RAW_REF, "snap-1", InternalContractVersionId.of("cv-1"), "/orderAmount"),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.unassigned());
    }

    private static DevOnlyRegistrationRequest request(String payload, FieldExecutionStatus status, String taskId) {
        return request(payload.getBytes(StandardCharsets.UTF_8), status, taskId);
    }

    private static DevOnlyRegistrationRequest request(byte[] payload, FieldExecutionStatus status, String taskId) {
        boolean mapped = status == FieldExecutionStatus.MAPPED;
        return new DevOnlyRegistrationRequest(
                true,
                RAW_REF,
                "snap-1",
                InternalContractVersionId.of("cv-1"),
                "/orderAmount",
                payload,
                status,
                mapped ? Optional.of("mv-1") : Optional.empty(),
                Optional.empty(),
                mapped ? Optional.of("AMT.ORD.ORIGINAL") : Optional.empty(),
                taskId,
                OBSERVED_AT);
    }
}
