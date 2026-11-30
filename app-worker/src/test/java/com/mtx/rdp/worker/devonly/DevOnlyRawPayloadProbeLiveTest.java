package com.mtx.rdp.worker.devonly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.worker.devonly.DevOnlyRawPayloadProbe.CaseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class DevOnlyRawPayloadProbeLiveTest {

    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @Test
    @EnabledIfEnvironmentVariable(named = "MTX_RDP_DEV_PAYLOAD_PROBE", matches = "true")
    void localDatabaseSavesAndReadsProbePayloads() {
        DevOnlyRawPayloadProbeSettings settings = DevOnlyRawPayloadProbeSettings.from(System.getenv());
        DevOnlyRawPayloadProbe.Report report = new DevOnlyRawPayloadProbe().run(settings);
        System.out.print(report.toDisplayString());

        assertEquals("保存前拒绝", report.nullOutcome());
        assertTrue(report.cleaned(), report.toDisplayString());
        assertEquals(0, report.rowsAfterCleanup());
        assertEquals(EMPTY_SHA256, find(report, "empty").sha256());
        assertTrue(find(report, "empty").matched());
        assertTrue(find(report, "special-bytes").matched());
        assertTrue(find(report, "historical-observed").matched());
        assertTrue(find(report, "1mib").matched());
        assertNotEquals(find(report, "small").detail(), find(report, "small-repeat").detail());
        assertEquals(find(report, "small").sha256(), find(report, "small-repeat").sha256());
        boolean missed = false;
        for (CaseResult item : report.cases()) {
            if (missed) {
                assertNotEquals("匹配", item.outcome(), item.name());
            }
            if (!item.matched() && !"跳过".equals(item.outcome()) && !"未执行".equals(item.outcome())) {
                missed = true;
            }
            if ("跳过".equals(item.outcome()) || "未执行".equals(item.outcome())) {
                missed = true;
            }
        }
    }

    private static CaseResult find(DevOnlyRawPayloadProbe.Report report, String name) {
        return report.cases().stream().filter(item -> item.name().equals(name)).findFirst().orElseThrow();
    }
}
