package com.mtx.rdp.core.standardization;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ContentDigestCalculatorTest {

    private static final ObservationIdentity IDENTITY = new ObservationIdentity(
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff"),
            "snap-1",
            InternalContractVersionId.of("cv-1"),
            "/orderAmount");

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    private static final String PINNED_OBSERVATION_SHA256 =
            "15d3df7ad389b3b100608c4cce7247f8ae91511868535522dee3c1ddf12b9178";

    private static final String PINNED_NORMALIZATION_SHA256 =
            "40a822d2a6c8f0358e4b22ec0ec234d87fc90ed5abf89db33e086176e39e853f";

    @Test
    void sameObservationInputProducesSameBytes() {
        ContentDigest first = observation("0", Presence.NUMERIC_TEXT, "mv-1", null, "AMT");
        ContentDigest second = observation("0", Presence.NUMERIC_TEXT, "mv-1", null, "AMT");

        assertEquals(first, second);
        assertEquals(ContentDigestCalculator.DIGEST_LENGTH, first.value().length);
        assertArrayEquals(first.value(), second.value());
    }

    @Test
    void contentFieldChangesChangeObservationDigest() {
        ContentDigest baseline = observation("0", Presence.NUMERIC_TEXT, "mv-1", null, "AMT");

        assertNotEquals(baseline, observation("1", Presence.NUMERIC_TEXT, "mv-1", null, "AMT"));
        assertNotEquals(baseline, observation("0", Presence.NUMERIC_ZERO, "mv-1", null, "AMT"));
        assertNotEquals(baseline, observation("0", Presence.OTHER_TEXT, "mv-1", null, "AMT"));
        assertNotEquals(baseline, observation("00", Presence.NUMERIC_TEXT, "mv-1", null, "AMT"));
        assertNotEquals(baseline, observation("0", Presence.NUMERIC_TEXT, "mv-2", null, "AMT"));
        assertNotEquals(baseline, observation("0", Presence.NUMERIC_TEXT, "mv-1", null, "QTY"));
        assertNotEquals(
                observation("0", Presence.NUMERIC_TEXT, "mv-1", null, "AMT"),
                observation("0", Presence.NUMERIC_TEXT, null, null, "mv-1"));
    }

    @Test
    void absentNullAndEmptyStringStayDistinct() {
        ContentDigest absent = observation(null, Presence.ABSENT, null, null, null);
        ContentDigest presentNull = observation(null, Presence.PRESENT_NULL, null, null, null);
        ContentDigest empty = observation("", Presence.EMPTY_STRING, null, null, null);
        ContentDigest numericZero = observation("0", Presence.NUMERIC_ZERO, null, null, null);
        ContentDigest numericText = observation("0", Presence.NUMERIC_TEXT, null, null, null);
        ContentDigest otherText = observation("0", Presence.OTHER_TEXT, null, null, null);

        assertNotEquals(absent, presentNull);
        assertNotEquals(presentNull, empty);
        assertNotEquals(empty, numericZero);
        assertNotEquals(numericZero, numericText);
        assertNotEquals(numericText, otherText);

        ContentDigest missingStandardValue =
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.empty()));
        ContentDigest emptyStandardValue =
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("")));
        assertNotEquals(missingStandardValue, emptyStandardValue);
    }

    @Test
    void mapIterationOrderDoesNotChangeDigest() {
        Map<String, String> mappingFirst = new LinkedHashMap<>();
        mappingFirst.put("mappingVersionId", "mv-1");
        mappingFirst.put("proposedType", "AMT");
        Map<String, String> typeFirst = new LinkedHashMap<>();
        typeFirst.put("proposedType", "AMT");
        typeFirst.put("mappingVersionId", "mv-1");
        assertNotEquals(mappingFirst.toString(), typeFirst.toString());

        ContentDigest fromMappingFirst = observation(
                "0",
                Presence.NUMERIC_TEXT,
                mappingFirst.get("mappingVersionId"),
                null,
                mappingFirst.get("proposedType"));
        ContentDigest fromTypeFirst = observation(
                "0",
                Presence.NUMERIC_TEXT,
                typeFirst.get("mappingVersionId"),
                null,
                typeFirst.get("proposedType"));

        assertEquals(fromMappingFirst, fromTypeFirst);
    }

    @Test
    void observationAndNormalizationDomainsStaySeparate() {
        ContentDigest observation = observation("0", Presence.OTHER_TEXT, null, null, null);
        ContentDigest normalization =
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("0")));

        assertNotEquals(ContentDigestCalculator.OBSERVATION_DOMAIN_V1, ContentDigestCalculator.NORMALIZATION_DOMAIN_V1);
        assertNotEquals(observation, normalization);
    }

    @Test
    void taskIdObservedAtAndIdentityDoNotChangeObservationDigest() {
        ContentDigest digest = observation("88.50", Presence.NUMERIC_TEXT, "mv-1", null, "AMT");
        FieldFact first = fact(digest, "task-1", OBSERVED_AT, "/orderAmount");
        FieldFact later = fact(digest, "task-2", OBSERVED_AT.plusSeconds(30), "/payAmount");

        assertEquals(ContentDigestCalculator.observation(first), ContentDigestCalculator.observation(later));
        assertEquals(digest, ContentDigestCalculator.observation(first));
        assertNotEquals(first.taskId(), later.taskId());
        assertNotEquals(first.observedAt(), later.observedAt());
        assertNotEquals(first.observationIdentity(), later.observationIdentity());
    }

    @Test
    void digestBytesCannotBeMutatedFromOutside() {
        ContentDigest digest = observation("0", Presence.NUMERIC_TEXT, null, null, null);
        byte[] exposed = digest.value();
        exposed[0] = (byte) (exposed[0] + 1);

        assertEquals(ContentDigestCalculator.DIGEST_LENGTH, digest.value().length);
        assertNotEquals(exposed[0], digest.value()[0]);
    }

    @Test
    void v1DomainAndAlgorithmMatchPinnedBytes() {
        assertEquals("SHA-256", ContentDigestCalculator.ALGORITHM_ID);
        assertEquals("rdp.field-fact-digest.v1", ContentDigestCalculator.OBSERVATION_DOMAIN_V1);
        assertEquals("rdp.normalization-digest.v1", ContentDigestCalculator.NORMALIZATION_DOMAIN_V1);

        ContentDigest observation = observation("0", Presence.NUMERIC_TEXT, null, null, "AMT");
        ContentDigest normalization =
                ContentDigestCalculator.normalization(new NormalizationDigestInput(Optional.of("0")));

        assertArrayEquals(HexFormat.of().parseHex(PINNED_OBSERVATION_SHA256), observation.value());
        assertArrayEquals(HexFormat.of().parseHex(PINNED_NORMALIZATION_SHA256), normalization.value());
    }

    @Test
    void unicodeCodePointsStayUnnormalized() {
        String composed = "\u00e9";
        String decomposed = "e\u0301";

        assertNotEquals(composed, decomposed);
        assertNotEquals(
                observation(composed, Presence.OTHER_TEXT, null, null, null),
                observation(decomposed, Presence.OTHER_TEXT, null, null, null));
    }

    @Test
    void calculatorRejectsIllegalObservationLiterals() {
        assertThrows(IllegalArgumentException.class,
                () -> observation("x", Presence.ABSENT, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> observation(null, Presence.EMPTY_STRING, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> observation("", Presence.NUMERIC_TEXT, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> observation("0", Presence.NON_SCALAR, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> observation("0", Presence.NUMERIC_TEXT, " ", null, null));
        assertThrows(IllegalArgumentException.class,
                () -> ContentDigestCalculator.normalization(null));
        assertThrows(IllegalArgumentException.class,
                () -> new NormalizationDigestInput(null));
    }

    private static ContentDigest observation(
            String rawText,
            Presence presence,
            String mappingVersionId,
            String conflictDecisionId,
            String proposedType) {
        return ContentDigestCalculator.observation(
                presence,
                optional(rawText),
                optional(mappingVersionId),
                optional(conflictDecisionId),
                optional(proposedType));
    }

    private static Optional<String> optional(String value) {
        return value == null ? Optional.empty() : Optional.of(value);
    }

    private static FieldFact fact(ContentDigest digest, String taskId, Instant observedAt, String fieldPath) {
        return new FieldFact(
                new ObservationIdentity(
                        IDENTITY.rawPayloadRef(),
                        IDENTITY.snapshotId(),
                        IDENTITY.contractVersionId(),
                        fieldPath),
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT"),
                digest,
                taskId,
                observedAt);
    }
}
