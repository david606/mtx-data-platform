package com.mtx.rdp.worker.devonly;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.worker.devonly.DevOnlyRawPayloadProbe.PlannedCase;
import com.mtx.rdp.worker.payload.RawPayloadRoundTripResult;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DevOnlyRawPayloadProbeTest {

    @Test
    void acceptsOnlyLoopbackDevDatabaseAndHidesPassword() {
        DevOnlyRawPayloadProbeSettings settings = new DevOnlyRawPayloadProbeSettings(
                "127.0.0.1", 3306, "mtx_rdp_dev_only", "mtx_rdp_dev", "secret-value");

        assertEquals("127.0.0.1", settings.host());
        assertFalse(settings.toString().contains("secret-value"));
        assertThrows(IllegalArgumentException.class,
                () -> new DevOnlyRawPayloadProbeSettings(
                        "192.168.1.50", 3306, "mtx_rdp_dev_only", "mtx_rdp_dev", "secret-value"));
        assertThrows(IllegalArgumentException.class,
                () -> new DevOnlyRawPayloadProbeSettings(
                        "127.0.0.1", 3306, "trade_flow", "mtx_rdp_dev", "secret-value"));
        assertThrows(IllegalArgumentException.class,
                () -> new DevOnlyRawPayloadProbeSettings(
                        "127.0.0.1", 3306, "mtx_rdp_dev_only", "root", "secret-value"));
    }

    @Test
    void probeStaysOffUntilExplicitlyEnabled() {
        assertThrows(IllegalArgumentException.class,
                () -> DevOnlyRawPayloadProbeSettings.from(Map.of(
                        "MTX_RDP_DEV_MYSQL_HOST", "127.0.0.1",
                        "MTX_RDP_DEV_MYSQL_PORT", "3306",
                        "MTX_RDP_DEV_MYSQL_USER", "mtx_rdp_dev",
                        "MTX_RDP_DEV_MYSQL_PASSWORD", "secret-value")));
    }

    @Test
    void ladderStopsAtPacketAndBuildsSpecialBytes() {
        var planned = DevOnlyRawPayloadProbe.plan(67_108_864L);
        assertEquals("empty", planned.get(0).name());
        assertEquals(0, DevOnlyRawPayloadProbe.payload(planned.get(0)).length);
        byte[] special = DevOnlyRawPayloadProbe.payload(planned.get(1));
        assertEquals((byte) 0xff, special[0]);
        assertEquals((byte) 0x00, special[2]);
        assertEquals(DevOnlyRawPayloadProbe.HISTORICAL_OBSERVED_BYTES,
                planned.stream().filter(item -> item.name().equals("historical-observed")).findFirst().orElseThrow()
                        .length());
        assertTrue(planned.stream().anyMatch(item -> item.name().equals("32mib") && item.skipReason().isEmpty()));

        var blocked = DevOnlyRawPayloadProbe.plan(1_048_576L);
        PlannedCase oneMib = blocked.stream().filter(item -> item.name().equals("1mib")).findFirst().orElseThrow();
        assertEquals("不小于 max_allowed_packet，不发送", oneMib.skipReason());
        assertEquals(
                "DELETE FROM mtx_rdp_dev_only.dev_only_raw_payload_probe",
                DevOnlyRawPayloadProbe.CLEANUP_SQL);
    }

    @Test
    void patternIsStableAndContainsZero() {
        DevOnlyRawPayloadProbe.PlannedCase historical = DevOnlyRawPayloadProbe.plan(67_108_864L).stream()
                .filter(item -> item.name().equals("historical-observed"))
                .findFirst()
                .orElseThrow();
        byte[] first = DevOnlyRawPayloadProbe.payload(historical);
        byte[] second = DevOnlyRawPayloadProbe.payload(historical);

        assertEquals(DevOnlyRawPayloadProbe.HISTORICAL_OBSERVED_BYTES, first.length);
        assertArrayEquals(first, second);
        boolean zero = false;
        for (byte value : first) {
            if (value == 0) {
                zero = true;
                break;
            }
        }
        assertTrue(zero);
    }

    @Test
    void uncertainResultsAbandonTheConnection() {
        assertTrue(DevOnlyRawPayloadProbe.mustAbandon(
                RawPayloadRoundTripResult.commitUnknown("提交结果未知")));
        assertTrue(DevOnlyRawPayloadProbe.mustAbandon(
                RawPayloadRoundTripResult.connectionDiscarded(RawPayloadRef.generate())));
        assertTrue(DevOnlyRawPayloadProbe.mustAbandon(
                RawPayloadRoundTripResult.saveFailed("未能开始本次保存事务", false)));
        assertFalse(DevOnlyRawPayloadProbe.mustAbandon(
                RawPayloadRoundTripResult.saveFailed("已回滚")));
        assertFalse(DevOnlyRawPayloadProbe.mustAbandon(
                RawPayloadRoundTripResult.matched(RawPayloadRef.generate())));
        assertTrue(DevOnlyRawPayloadProbe.heapPressure(80, 100));
        assertFalse(DevOnlyRawPayloadProbe.heapPressure(10, 100));
    }
}
