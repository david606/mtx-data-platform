package com.mtx.rdp.core.standardization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class IdentityTypesTest {

    private static final RawPayloadRef RAW_REF =
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    @Test
    void observationIdentityKeepsAcceptedComponentsOnly() {
        ObservationIdentity identity = observation("snap-1", "cv-1", "/orderAmount");

        List<String> names = Arrays.stream(ObservationIdentity.class.getRecordComponents())
                .map(component -> component.getName())
                .toList();

        assertEquals(List.of("rawPayloadRef", "snapshotId", "contractVersionId", "fieldPath"), names);
    }

    @Test
    void observationIdentityEqualityRequiresAllComponents() {
        ObservationIdentity base = observation("snap-1", "cv-1", "/orderAmount");

        assertEquals(base, observation("snap-1", "cv-1", "/orderAmount"));
        assertNotEquals(base, observation("snap-2", "cv-1", "/orderAmount"));
        assertNotEquals(base, observation("snap-1", "cv-2", "/orderAmount"));
        assertNotEquals(base, observation("snap-1", "cv-1", "/payAmount"));
        assertNotEquals(base, new ObservationIdentity(
                RawPayloadRef.parse("11111111-1111-4111-8111-111111111111"),
                "snap-1", InternalContractVersionId.of("cv-1"), "/orderAmount"));
    }

    @Test
    void observationIdentityRejectsMissingOrBlankValues() {
        assertThrows(IllegalArgumentException.class, () -> new ObservationIdentity(
                null, "snap-1", InternalContractVersionId.of("cv-1"), "/orderAmount"));
        assertThrows(IllegalArgumentException.class, () -> new ObservationIdentity(
                RAW_REF, " ", InternalContractVersionId.of("cv-1"), "/orderAmount"));
        assertThrows(IllegalArgumentException.class, () -> new ObservationIdentity(
                RAW_REF, "snap-1", InternalContractVersionId.absent(), "/orderAmount"));
        assertThrows(IllegalArgumentException.class, () -> new ObservationIdentity(
                RAW_REF, "snap-1", InternalContractVersionId.of("cv-1"), " "));
    }

    @Test
    void normalizationIdentityKeepsAcceptedComponentsOnly() {
        NormalizationIdentity identity = normalizationIdentity();

        List<String> names = Arrays.stream(NormalizationIdentity.class.getRecordComponents())
                .map(component -> component.getName())
                .toList();

        assertEquals(
                List.of("observationIdentity", "normalizationRuleVersion", "conversionRuleVersion"),
                names);
    }

    @Test
    void normalizationIdentityDistinguishesRuleVersionStates() {
        NormalizationIdentity base = normalizationIdentity();

        NormalizationIdentity assignedNormalization = new NormalizationIdentity(
                base.observationIdentity(),
                NormalizationRuleVersion.assigned("nr-1"),
                ConversionRuleVersion.unassigned());
        NormalizationIdentity assignedConversion = new NormalizationIdentity(
                base.observationIdentity(),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.assigned("cr-1"));
        NormalizationIdentity notApplicableConversion = new NormalizationIdentity(
                base.observationIdentity(),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.notApplicable());

        assertNotEquals(base, assignedNormalization);
        assertNotEquals(base, assignedConversion);
        assertNotEquals(assignedConversion, notApplicableConversion);
        assertNotEquals(ConversionRuleVersion.unassigned(), ConversionRuleVersion.notApplicable());
    }

    @Test
    void normalizationIdentityRejectsNulls() {
        assertThrows(IllegalArgumentException.class, () -> new NormalizationIdentity(
                null, NormalizationRuleVersion.unassigned(), ConversionRuleVersion.unassigned()));
        assertThrows(IllegalArgumentException.class, () -> new NormalizationIdentity(
                observation("snap-1", "cv-1", "/orderAmount"), null, ConversionRuleVersion.unassigned()));
        assertThrows(IllegalArgumentException.class, () -> new NormalizationIdentity(
                observation("snap-1", "cv-1", "/orderAmount"),
                NormalizationRuleVersion.unassigned(),
                null));
    }

    @Test
    void versionFixKeyIncludesOnlyObservationTaskAndStage() {
        VersionFixKey key = versionFixKey("task-1");

        List<String> names = Arrays.stream(VersionFixKey.class.getRecordComponents())
                .map(component -> component.getName())
                .toList();

        assertEquals(List.of("observationIdentity", "taskId", "stage"), names);
        assertEquals(key, versionFixKey("task-1"));
        assertNotEquals(key, versionFixKey("task-2"));
    }

    @Test
    void versionFixKeyRejectsMissingValues() {
        assertThrows(IllegalArgumentException.class, () -> new VersionFixKey(
                null, "task-1", VersionFixKey.Stage.NORMALIZATION));
        assertThrows(IllegalArgumentException.class, () -> new VersionFixKey(
                observation("snap-1", "cv-1", "/orderAmount"), " ", VersionFixKey.Stage.NORMALIZATION));
        assertThrows(IllegalArgumentException.class, () -> new VersionFixKey(
                observation("snap-1", "cv-1", "/orderAmount"), "task-1", null));
    }

    private static ObservationIdentity observation(String snapshotId, String contractVersion, String fieldPath) {
        return new ObservationIdentity(
                RAW_REF, snapshotId, InternalContractVersionId.of(contractVersion), fieldPath);
    }

    private static NormalizationIdentity normalizationIdentity() {
        return new NormalizationIdentity(
                observation("snap-1", "cv-1", "/orderAmount"),
                NormalizationRuleVersion.unassigned(),
                ConversionRuleVersion.unassigned());
    }

    private static VersionFixKey versionFixKey(String taskId) {
        return new VersionFixKey(
                observation("snap-1", "cv-1", "/orderAmount"),
                taskId,
                VersionFixKey.Stage.NORMALIZATION);
    }
}
