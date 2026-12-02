package com.mtx.rdp.pipeline.devonly;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.standardization.ContentDigestCalculator;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DevOnlyJsonFieldPassTest {

    private static final RawPayloadRef RAW_REF =
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    private static final DevOnlyFieldMapping ITEM = new DevOnlyFieldMapping(
            "item", "ITEM.NAME", "mv-1", true);

    private static final DevOnlyFieldMapping AMOUNT = new DevOnlyFieldMapping(
            "amount", "AMT.ORD.ORIGINAL", "mv-1", true);

    private final DevOnlyJsonFieldPass pass = new DevOnlyJsonFieldPass();

    @Test
    void stringFieldIsExtractedAndMapped() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.Registered registered = registered(
                pass.execute(request("{\"item\":\"tea\"}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals(Presence.OTHER_TEXT, registered.presence());
        DevOnlyJsonFieldOutcome.Registered escaped = registered(pass.execute(
                request("{\"item\":\"a\\\"b\"}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(new InMemoryIdentityRegistry())));
        assertEquals(Optional.of("a\"b"), escaped.literal());
        assertEquals(Optional.of("tea"), registered.literal());
        assertEquals(FieldExecutionStatus.MAPPED, registered.executionStatus());
        assertEquals(DevOnlyJsonFieldOutcome.PASSTHROUGH_NOTE, registered.normalizationNote());
        assertInstanceOf(ObservationRegisterResult.Accepted.class, registered.observation());
        assertInstanceOf(NormalizationRegisterResult.Accepted.class, registered.normalization().orElseThrow());
    }

    @Test
    void numberFieldIsExtractedAndMapped() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.Registered registered = registered(
                pass.execute(request("{\"amount\":42}", "amount", List.of(AMOUNT)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals(Presence.NUMERIC_TEXT, registered.presence());
        assertEquals(Optional.of("42"), registered.literal());
        assertEquals(FieldExecutionStatus.MAPPED, registered.executionStatus());
        assertInstanceOf(NormalizationRegisterResult.Accepted.class, registered.normalization().orElseThrow());
    }

    @Test
    void numericZeroStaysDistinctFromText() {
        DevOnlyJsonFieldOutcome.Registered registered = registered(pass.execute(
                request("{\"amount\":0.00}", "amount", List.of(AMOUNT)), InMemoryDevOnlyFieldIdentityRegistry.of(new InMemoryIdentityRegistry())));

        assertEquals(Presence.NUMERIC_ZERO, registered.presence());
        assertEquals(Optional.of("0.00"), registered.literal());
    }

    @Test
    void missingFieldIsUnmappedEvenWhenMappingExists() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.Registered registered = registered(
                pass.execute(request("{}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals(Presence.ABSENT, registered.presence());
        assertEquals(Optional.empty(), registered.literal());
        assertEquals(FieldExecutionStatus.UNMAPPED, registered.executionStatus());
        assertTrue(registered.normalization().isEmpty());
        assertTrue(registry.findNormalization(normalizationIdentity("item")).isEmpty());
    }

    @Test
    void jsonNullIsPresentNull() {
        DevOnlyJsonFieldOutcome.Registered registered = registered(pass.execute(
                request("{\"item\":null}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(new InMemoryIdentityRegistry())));

        assertEquals(Presence.PRESENT_NULL, registered.presence());
        assertEquals(Optional.empty(), registered.literal());
        assertEquals(FieldExecutionStatus.MAPPED, registered.executionStatus());
    }

    @Test
    void emptyStringIsEmptyString() {
        DevOnlyJsonFieldOutcome.Registered registered = registered(pass.execute(
                request("{\"item\":\"\"}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(new InMemoryIdentityRegistry())));

        assertEquals(Presence.EMPTY_STRING, registered.presence());
        assertEquals(Optional.of(""), registered.literal());
    }

    @Test
    void objectIsNotRegisteredAsScalar() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.NotScalar outcome = assertInstanceOf(
                DevOnlyJsonFieldOutcome.NotScalar.class,
                pass.execute(request("{\"item\":{\"nested\":1}}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals("OBJECT", outcome.valueKind());
        assertTrue(registry.findObservation(observationIdentity("item")).isEmpty());
    }

    @Test
    void arrayIsNotRegisteredAsScalar() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.NotScalar outcome = assertInstanceOf(
                DevOnlyJsonFieldOutcome.NotScalar.class,
                pass.execute(request("{\"item\":[1]}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals("ARRAY", outcome.valueKind());
        assertTrue(registry.findObservation(observationIdentity("item")).isEmpty());
    }

    @Test
    void booleanIsNotMappedAsText() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.NotScalar outcome = assertInstanceOf(
                DevOnlyJsonFieldOutcome.NotScalar.class,
                pass.execute(request("{\"item\":true}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals("BOOLEAN", outcome.valueKind());
        assertTrue(registry.findObservation(observationIdentity("item")).isEmpty());
    }

    @Test
    void trailingCommaIsRejected() {
        assertRejectedWithoutRegistration("{\"item\":\"tea\",}");
    }

    @Test
    void trailingCommaWithWhitespaceIsRejected() {
        assertRejectedWithoutRegistration("{\"item\":\"tea\",   ");
    }

    @Test
    void nestedTrailingCommaWithWhitespaceIsRejected() {
        assertRejectedWithoutRegistration("{\"item\":{\"name\":\"tea\",   ");
    }

    @Test
    void numberBeyondParserRangeIsRejected() {
        assertRejectedWithoutRegistration("{\"item\":1e9999999999}");
    }

    @Test
    void illegalJsonIsRejected() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.Rejected rejected = assertInstanceOf(
                DevOnlyJsonFieldOutcome.Rejected.class,
                pass.execute(request("{", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals("DEV_ONLY 报文不是合法 JSON", rejected.reason());
        assertTrue(registry.findObservation(observationIdentity("item")).isEmpty());
    }

    @Test
    void mappingCanRefuseNormalization() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        DevOnlyFieldMapping blocked = new DevOnlyFieldMapping("item", "ITEM.NAME", "mv-1", false);

        DevOnlyJsonFieldOutcome.Registered registered = registered(
                pass.execute(request("{\"item\":\"tea\"}", "item", List.of(blocked)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals(FieldExecutionStatus.MAPPED, registered.executionStatus());
        assertTrue(registered.normalization().isEmpty());
        assertTrue(registry.findNormalization(normalizationIdentity("item")).isEmpty());
    }

    @Test
    void unmatchedFieldDoesNotNormalize() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.Registered registered = registered(
                pass.execute(request("{\"item\":\"tea\"}", "item", List.of()), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals(FieldExecutionStatus.UNMAPPED, registered.executionStatus());
        assertTrue(registered.normalization().isEmpty());
    }

    @Test
    void sameContentRegistersAsExisting() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        DevOnlyJsonFieldRequest request = request("{\"item\":\"tea\"}", "item", List.of(ITEM));

        DevOnlyJsonFieldOutcome.Registered first = registered(pass.execute(request, InMemoryDevOnlyFieldIdentityRegistry.of(registry)));
        DevOnlyJsonFieldOutcome.Registered second = registered(pass.execute(request, InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertSame(
                assertInstanceOf(ObservationRegisterResult.Accepted.class, first.observation()).registered(),
                assertInstanceOf(ObservationRegisterResult.Existing.class, second.observation()).registered());
        assertSame(
                assertInstanceOf(NormalizationRegisterResult.Accepted.class, first.normalization().orElseThrow())
                        .registered(),
                assertInstanceOf(NormalizationRegisterResult.Existing.class, second.normalization().orElseThrow())
                        .registered());
    }

    @Test
    void changedContentConflictsAndKeepsFirstNormalization() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        pass.execute(request("{\"item\":\"tea\"}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry));

        DevOnlyJsonFieldOutcome.Registered conflict = registered(
                pass.execute(request("{\"item\":\"coffee\"}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertInstanceOf(ObservationRegisterResult.Conflict.class, conflict.observation());
        assertTrue(conflict.normalization().isEmpty());
        assertEquals(Optional.of("tea"), registry.findObservation(observationIdentity("item")).orElseThrow().rawText());
        assertEquals(
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("tea"))),
                registry.findNormalization(normalizationIdentity("item")).orElseThrow().contentDigest());
    }

    @Test
    void differentMappingVersionConflictsOnTheSameIdentity() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        pass.execute(request("{\"item\":\"tea\"}", "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry));
        DevOnlyFieldMapping nextVersion = new DevOnlyFieldMapping("item", "ITEM.NAME", "mv-2", true);

        DevOnlyJsonFieldOutcome.Registered conflict = registered(
                pass.execute(request("{\"item\":\"tea\"}", "item", List.of(nextVersion)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        ObservationRegisterResult.Conflict observation =
                assertInstanceOf(ObservationRegisterResult.Conflict.class, conflict.observation());
        assertEquals(Optional.of("mv-1"), observation.registered().mappingVersionId());
        assertTrue(conflict.normalization().isEmpty());
        assertEquals(
                Optional.of("mv-1"),
                registry.findObservation(observationIdentity("item")).orElseThrow().mappingVersionId());
    }

    @Test
    void duplicateMappingsDoNotPickOne() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        DevOnlyFieldMapping other = new DevOnlyFieldMapping("item", "ITEM.OTHER", "mv-9", true);

        DevOnlyJsonFieldOutcome.Registered registered = registered(pass.execute(
                request("{\"item\":\"tea\"}", "item", List.of(ITEM, other)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals(FieldExecutionStatus.CONFLICT, registered.executionStatus());
        assertEquals(Optional.of(DevOnlyJsonFieldPass.CONFLICT_DECISION_ID),
                assertInstanceOf(ObservationRegisterResult.Accepted.class, registered.observation())
                        .registered()
                        .conflictDecisionId());
        assertTrue(registered.normalization().isEmpty());
    }

    @Test
    void rawPayloadBytesStayUnchanged() {
        byte[] original = "{\"item\":\"tea\"}".getBytes(StandardCharsets.UTF_8);
        byte[] snapshot = original.clone();
        DevOnlyJsonFieldRequest request = request(original, "item", List.of(ITEM));
        original[0] = 'x';

        pass.execute(request, InMemoryDevOnlyFieldIdentityRegistry.of(new InMemoryIdentityRegistry()));
        byte[] returned = request.rawPayload();
        returned[1] = 'y';

        assertArrayEquals(snapshot, request.rawPayload());
    }

    private void assertRejectedWithoutRegistration(String json) {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

        DevOnlyJsonFieldOutcome.Rejected rejected = assertInstanceOf(
                DevOnlyJsonFieldOutcome.Rejected.class,
                pass.execute(request(json, "item", List.of(ITEM)), InMemoryDevOnlyFieldIdentityRegistry.of(registry)));

        assertEquals("DEV_ONLY 报文不是合法 JSON", rejected.reason());
        assertTrue(registry.findObservation(observationIdentity("item")).isEmpty());
        assertTrue(registry.findNormalization(normalizationIdentity("item")).isEmpty());
    }

    private static DevOnlyJsonFieldOutcome.Registered registered(DevOnlyJsonFieldOutcome outcome) {
        return assertInstanceOf(DevOnlyJsonFieldOutcome.Registered.class, outcome);
    }

    private static DevOnlyJsonFieldRequest request(String json, String fieldPath, List<DevOnlyFieldMapping> mappings) {
        return request(json.getBytes(StandardCharsets.UTF_8), fieldPath, mappings);
    }

    private static DevOnlyJsonFieldRequest request(
            byte[] json, String fieldPath, List<DevOnlyFieldMapping> mappings) {
        return new DevOnlyJsonFieldRequest(
                true,
                json,
                RAW_REF,
                "snap-1",
                InternalContractVersionId.of("cv-1"),
                fieldPath,
                mappings,
                "task-1",
                OBSERVED_AT);
    }

    private static ObservationIdentity observationIdentity(String fieldPath) {
        return new ObservationIdentity(RAW_REF, "snap-1", InternalContractVersionId.of("cv-1"), fieldPath);
    }

    private static NormalizationIdentity normalizationIdentity(String fieldPath) {
        return new NormalizationIdentity(
                observationIdentity(fieldPath),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.unassigned());
    }
}
