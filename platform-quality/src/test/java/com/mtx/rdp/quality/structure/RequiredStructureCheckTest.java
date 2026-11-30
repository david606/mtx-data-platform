package com.mtx.rdp.quality.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class RequiredStructureCheckTest {

    private final RequiredStructureCheck check = new RequiredStructureCheck();

    @Test
    void passesWhenFieldIsPresent() {
        QualityResult result = check.check(PipelineExecutionContext.create(), payload("order=1"));
        assertInstanceOf(QualityResult.Passed.class, result);
    }

    @Test
    void rejectsTextWithoutField() {
        QualityResult result = check.check(PipelineExecutionContext.create(), payload("hello"));
        QualityResult.Rejected rejected = assertInstanceOf(QualityResult.Rejected.class, result);
        assertEquals(RequiredStructureCheck.INCOMPLETE, rejected.detail());
    }

    @Test
    void missingInputFailsTheCheck() {
        assertThrows(IllegalArgumentException.class, () -> check.check(PipelineExecutionContext.create(), null));
    }

    private static TransformedPayload payload(String text) {
        return new TransformedPayload(text.getBytes(StandardCharsets.UTF_8), "store-a", text);
    }
}
