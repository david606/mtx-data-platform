package com.mtx.rdp.core.standardization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class RuleVersionStateTest {

    @Test
    void normalizationRuleVersionHasAssignedAndUnassignedStates() {
        NormalizationRuleVersion assigned = NormalizationRuleVersion.assigned("nr-1");
        NormalizationRuleVersion unassigned = NormalizationRuleVersion.unassigned();

        assertEquals("nr-1", ((NormalizationRuleVersion.Assigned) assigned).versionId());
        assertNotEquals(assigned, unassigned);
        assertSame(unassigned, NormalizationRuleVersion.unassigned());
    }

    @Test
    void normalizationRuleVersionAssignedRequiresNonBlankId() {
        assertThrows(IllegalArgumentException.class, () -> NormalizationRuleVersion.assigned(null));
        assertThrows(IllegalArgumentException.class, () -> NormalizationRuleVersion.assigned(" "));
    }

    @Test
    void conversionRuleVersionHasThreeDistinctStates() {
        ConversionRuleVersion assigned = ConversionRuleVersion.assigned("cr-1");
        ConversionRuleVersion unassigned = ConversionRuleVersion.unassigned();
        ConversionRuleVersion notApplicable = ConversionRuleVersion.notApplicable();

        assertEquals("cr-1", ((ConversionRuleVersion.Assigned) assigned).versionId());
        assertNotEquals(assigned, unassigned);
        assertNotEquals(assigned, notApplicable);
        assertNotEquals(unassigned, notApplicable);
        assertSame(unassigned, ConversionRuleVersion.unassigned());
        assertSame(notApplicable, ConversionRuleVersion.notApplicable());
    }

    @Test
    void conversionRuleVersionAssignedRequiresNonBlankId() {
        assertThrows(IllegalArgumentException.class, () -> ConversionRuleVersion.assigned(null));
        assertThrows(IllegalArgumentException.class, () -> ConversionRuleVersion.assigned(" "));
    }
}
