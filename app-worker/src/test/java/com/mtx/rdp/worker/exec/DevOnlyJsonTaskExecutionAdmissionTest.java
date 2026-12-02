package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DevOnlyJsonTaskExecutionAdmissionTest {

    @Test
    void rejectsNonDevOnlyBeforeConnection() {
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyJsonTaskExecutionAdmission.decide(
                false, true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only");

        assertFalse(decision.allowed());
        assertEquals("只允许 DEV_ONLY 请求", decision.reason());
    }

    @Test
    void rejectsNonLoopbackHost() {
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyJsonTaskExecutionAdmission.decide(
                true, true, "LOCAL", "DEV_ONLY", "192.168.1.50", 3306, "mtx_rdp_dev_only");

        assertFalse(decision.allowed());
    }

    @Test
    void rejectsWrongDatabase() {
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyJsonTaskExecutionAdmission.decide(
                true, true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "other_database");

        assertFalse(decision.allowed());
    }

    @Test
    void allowsConfiguredDevOnlyLoopback() {
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyJsonTaskExecutionAdmission.decide(
                true, true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only");

        assertTrue(decision.allowed());
    }
}