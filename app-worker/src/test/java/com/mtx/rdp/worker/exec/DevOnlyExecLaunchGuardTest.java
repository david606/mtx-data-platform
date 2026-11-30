package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DevOnlyExecLaunchGuardTest {

    @Test
    void defaultDisabledAndNonLocalTargetsAreRejected() {
        assertFalse(decide(false, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only").allowed());
        assertFalse(decide(true, "COMPANY", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only").allowed());
        assertFalse(decide(true, "PRODUCTION", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only").allowed());
        assertFalse(decide(true, "LOCAL", "PROD", "127.0.0.1", 3306, "mtx_rdp_dev_only").allowed());
        assertFalse(decide(true, "LOCAL", "DEV_ONLY", "192.168.1.50", 3306, "mtx_rdp_dev_only").allowed());
        assertFalse(decide(true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3307, "mtx_rdp_dev_only").allowed());
        assertFalse(decide(true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "other_database").allowed());
    }

    @Test
    void explicitLocalLoopbackIsAllowed() {
        assertTrue(decide(true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only").allowed());
        assertTrue(decide(true, "LOCAL", "DEV_ONLY", "localhost", 3306, "mtx_rdp_dev_only").allowed());
        assertTrue(decide(true, "LOCAL", "DEV_ONLY", "::1", 3306, "mtx_rdp_dev_only").allowed());
    }

    private static DevOnlyExecLaunchGuard.Decision decide(
            boolean enabled, String placement, String scope, String host, int port, String database) {
        return DevOnlyExecLaunchGuard.decide(enabled, placement, scope, host, port, database);
    }
}
