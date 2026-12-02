package com.mtx.rdp.core.standardization;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FieldFactTest {

    private static final ObservationIdentity IDENTITY = new ObservationIdentity(
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff"),
            "snap-1",
            InternalContractVersionId.of("cv-1"),
            "/orderAmount");

    private static final ContentDigest DIGEST = new ContentDigest(new byte[] {1, 2, 3});

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    @Test
    void mappedFactRequiresMappingVersionAndProposedType() {
        FieldFact valid = fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"), Optional.empty(), Optional.of("AMT.ORD.ORIGINAL"));

        assertEquals(FieldExecutionStatus.MAPPED, valid.executionStatus());
        assertEquals(Optional.of("mv-1"), valid.mappingVersionId());
        assertEquals(Optional.of("AMT.ORD.ORIGINAL"), valid.proposedType());

        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.MAPPED,
                Optional.empty(), Optional.empty(), Optional.of("AMT.ORD.ORIGINAL")));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"), Optional.empty(), Optional.of(" ")));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"), Optional.of("cd-1"), Optional.of("AMT.ORD.ORIGINAL")));
    }

    @Test
    void unmappedFactAllowsNoReferencesAndOptionalType() {
        FieldFact noHit = fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty());
        FieldFact unidentified = fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.of("AMT.UNK.UNIDENTIFIED"));

        assertEquals(FieldExecutionStatus.UNMAPPED, noHit.executionStatus());
        assertEquals(FieldExecutionStatus.UNMAPPED, unidentified.executionStatus());
        assertEquals(Optional.of("AMT.UNK.UNIDENTIFIED"), unidentified.proposedType());

        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.of("mv-1"), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.of("cd-1"), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.of(" ")));
    }

    @Test
    void conflictFactRequiresConflictDecisionAndNoProposedType() {
        FieldFact valid = fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.CONFLICT,
                Optional.empty(), Optional.of("cd-1"), Optional.empty());

        assertEquals(FieldExecutionStatus.CONFLICT, valid.executionStatus());
        assertEquals(Optional.of("cd-1"), valid.conflictDecisionId());

        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.CONFLICT,
                Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.CONFLICT,
                Optional.of("mv-1"), Optional.of("cd-1"), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.CONFLICT,
                Optional.empty(), Optional.of("cd-1"), Optional.of("AMT.ORD.ORIGINAL")));
    }

    @Test
    void absentAndPresentNullHaveNoLiteral() {
        assertEquals(
                Optional.empty(),
                fact(Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                        Optional.empty(), Optional.empty(), Optional.empty()).rawText());
        assertEquals(
                Optional.empty(),
                fact(Optional.empty(), Presence.PRESENT_NULL, FieldExecutionStatus.UNMAPPED,
                        Optional.empty(), Optional.empty(), Optional.empty()).rawText());

        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of(""), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("null"), Presence.PRESENT_NULL, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
    }

    @Test
    void emptyStringRequiresAnEmptyLiteral() {
        assertEquals(
                Optional.of(""),
                fact(Optional.of(""), Presence.EMPTY_STRING, FieldExecutionStatus.UNMAPPED,
                        Optional.empty(), Optional.empty(), Optional.empty()).rawText());

        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.empty(), Presence.EMPTY_STRING, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("x"), Presence.EMPTY_STRING, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
    }

    @Test
    void numericAndTextPresencesRequireNonEmptyLiteral() {
        assertEquals(
                Optional.of("0"),
                fact(Optional.of("0"), Presence.NUMERIC_ZERO, FieldExecutionStatus.UNMAPPED,
                        Optional.empty(), Optional.empty(), Optional.empty()).rawText());
        assertEquals(
                Optional.of("88.50"),
                fact(Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                        Optional.empty(), Optional.empty(), Optional.empty()).rawText());
        assertEquals(
                Optional.of("待确认"),
                fact(Optional.of("待确认"), Presence.OTHER_TEXT, FieldExecutionStatus.UNMAPPED,
                        Optional.empty(), Optional.empty(), Optional.empty()).rawText());

        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.empty(), Presence.NUMERIC_ZERO, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of(""), Presence.NUMERIC_ZERO, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.empty(), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.empty(), Presence.OTHER_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
    }

    @Test
    void nonScalarNeverFormsFieldFact() {
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.empty(), Presence.NON_SCALAR, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty()));
    }

    @Test
    void onlyNonScalarIsExcludedFromFieldFacts() {
        assertFalse(Presence.NON_SCALAR.canFormFieldFact());
        assertTrue(Presence.ABSENT.canFormFieldFact());
        assertTrue(Presence.PRESENT_NULL.canFormFieldFact());
        assertTrue(Presence.EMPTY_STRING.canFormFieldFact());
        assertTrue(Presence.NUMERIC_ZERO.canFormFieldFact());
        assertTrue(Presence.NUMERIC_TEXT.canFormFieldFact());
        assertTrue(Presence.OTHER_TEXT.canFormFieldFact());
    }

    @Test
    void nullAndBlankValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                null, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty(), DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, null, Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty(), DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), null, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty(), DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, null,
                Optional.empty(), Optional.empty(), Optional.empty(), DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                null, Optional.empty(), Optional.empty(), DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), null, Optional.empty(), DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), null, DIGEST, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty(), null, "task-1", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty(), DIGEST, " ", OBSERVED_AT));
        assertThrows(IllegalArgumentException.class, () -> new FieldFact(
                IDENTITY, Optional.empty(), Presence.ABSENT, FieldExecutionStatus.UNMAPPED,
                Optional.empty(), Optional.empty(), Optional.empty(), DIGEST, "task-1", null));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.UNMAPPED,
                Optional.of(" "), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.CONFLICT,
                Optional.empty(), Optional.of(" "), Optional.empty()));
    }

    @Test
    void contentDigestCopiesAndComparesBytes() {
        byte[] source = {1, 2, 3};
        ContentDigest digest = new ContentDigest(source);
        source[0] = 9;

        assertArrayEquals(new byte[] {1, 2, 3}, digest.value());

        byte[] returned = digest.value();
        returned[1] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, digest.value());

        ContentDigest same = new ContentDigest(new byte[] {1, 2, 3});
        ContentDigest different = new ContentDigest(new byte[] {1, 2, 4});

        assertEquals(digest, same);
        assertEquals(digest.hashCode(), same.hashCode());
        assertNotEquals(digest, different);
        assertFalse(digest.toString().contains("1"));
        assertTrue(digest.toString().contains("length=3"));
    }

    @Test
    void contentDigestRejectsNullOrEmptyBytes() {
        assertThrows(IllegalArgumentException.class, () -> new ContentDigest(null));
        assertThrows(IllegalArgumentException.class, () -> new ContentDigest(new byte[0]));
    }

    @Test
    void fieldFactToStringDoesNotExposeRawText() {
        FieldFact fact = fact(
                Optional.of("88.50"), Presence.NUMERIC_TEXT, FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"), Optional.empty(), Optional.of("AMT.ORD.ORIGINAL"));

        assertFalse(fact.toString().contains("88.50"));
        assertTrue(fact.toString().contains("rawTextPresent=true"));
    }

    private static FieldFact fact(
            Optional<String> rawText,
            Presence presence,
            FieldExecutionStatus executionStatus,
            Optional<String> mappingVersionId,
            Optional<String> conflictDecisionId,
            Optional<String> proposedType) {

        return new FieldFact(
                IDENTITY,
                rawText,
                presence,
                executionStatus,
                mappingVersionId,
                conflictDecisionId,
                proposedType,
                DIGEST,
                "task-1",
                OBSERVED_AT);
    }
}
