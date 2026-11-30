package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import java.sql.Connection;
import org.junit.jupiter.api.Test;

class DevOnlyJdbcAdmissionTest {

    private static final String LOCAL_URL =
            "jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only?useSSL=false&server=10.0.0.8";

    @Test
    void parsesLoopbackUrlsAndRejectsAmbiguousForms() {
        assertTrue(DevOnlyJdbcUrl.read(LOCAL_URL).understood());
        assertEquals("localhost", DevOnlyJdbcUrl.read("jdbc:mysql://localhost:3306/mtx_rdp_dev_only").host());
        assertEquals("::1", DevOnlyJdbcUrl.read("jdbc:mysql://[::1]:3306/mtx_rdp_dev_only").host());
        assertEquals("192.168.1.50", DevOnlyJdbcUrl.read("jdbc:mysql://192.168.1.50:3306/mtx_rdp_dev_only").host());
        assertEquals(3307, DevOnlyJdbcUrl.read("jdbc:mysql://127.0.0.1:3307/mtx_rdp_dev_only").port());
        assertEquals("other_database", DevOnlyJdbcUrl.read("jdbc:mysql://127.0.0.1:3306/other_database").database());
        assertFalse(DevOnlyJdbcUrl.read("jdbc:mysql:loadbalance://127.0.0.1:3306/mtx_rdp_dev_only").understood());
        assertFalse(DevOnlyJdbcUrl.read("jdbc:mysql://address=(host=127.0.0.1)(port=3306)/mtx_rdp_dev_only").understood());
        assertFalse(DevOnlyJdbcUrl.read("jdbc:mysql://127.0.0.1:3306,10.0.0.1:3306/mtx_rdp_dev_only").understood());
        assertFalse(DevOnlyJdbcUrl.read("jdbc:mysql://user@127.0.0.1:3306/mtx_rdp_dev_only").understood());
        assertFalse(DevOnlyJdbcUrl.read("jdbc:mysql://::1:3306/mtx_rdp_dev_only").understood());
        assertFalse(DevOnlyJdbcUrl.read("jdbc:mysql://127.0.0.1/mtx_rdp_dev_only").understood());
    }

    @Test
    void localConnectionCanRunAndRejectedTargetsDoNotClaim() {
        assertEquals(DevOnlyExecRunResult.Kind.IDLE, run(open(LOCAL_URL)).kind());
        assertEquals(DevOnlyExecRunResult.Kind.IDLE, run(open("jdbc:mysql://localhost:3306/mtx_rdp_dev_only")).kind());
        assertEquals(DevOnlyExecRunResult.Kind.IDLE, run(open("jdbc:mysql://[::1]:3306/mtx_rdp_dev_only")).kind());

        reject(open("jdbc:mysql://192.168.1.50:3306/mtx_rdp_dev_only"));
        reject(open("jdbc:mysql://127.0.0.1:3307/mtx_rdp_dev_only"));
        reject(open("jdbc:mysql://127.0.0.1:3306/other_database", "other_database", false, false, false, false));
        reject(open(LOCAL_URL, "other_database", false, false, false, false));
        reject(DevOnlyJdbcConnectionDouble.open(LOCAL_URL, "mtx_rdp_dev_only", true, false, false, false));
        reject(DevOnlyJdbcConnectionDouble.open(LOCAL_URL, "mtx_rdp_dev_only", false, true, false, false));
        reject(DevOnlyJdbcConnectionDouble.open(LOCAL_URL, "mtx_rdp_dev_only", false, false, false, true));
        reject(DevOnlyJdbcConnectionDouble.open("throw", "mtx_rdp_dev_only", false, false, false, false));
    }

    @Test
    void checkedConnectionMustBeTheWorkerConnection() {
        HarnessFixture fixture = fixture(open(LOCAL_URL));
        Connection other = open(LOCAL_URL);

        DevOnlyExecRunResult result = DevOnlyExecEntry.admit(
                true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", fixture.worker, other);

        assertEquals(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, result.kind());
        assertEquals("校验连接与执行连接不一致", result.detail());
        verify(fixture.tasks, never()).claim(anyString(), any());
    }

    @Test
    void declaredNonLocalTargetDoesNotClaimEvenWhenConnectionIsLocal() {
        HarnessFixture fixture = fixture(open(LOCAL_URL));

        DevOnlyExecRunResult result = DevOnlyExecEntry.runOnce(
                true, "LOCAL", "DEV_ONLY", "192.168.1.50", 3306, "mtx_rdp_dev_only", fixture.worker);

        assertEquals(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, result.kind());
        verify(fixture.tasks, never()).claim(anyString(), any());
    }

    private static DevOnlyExecRunResult run(Connection connection) {
        HarnessFixture fixture = fixture(connection);
        return DevOnlyExecEntry.runOnce(
                true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", fixture.worker);
    }

    private static void reject(Connection connection) {
        HarnessFixture fixture = fixture(connection);
        DevOnlyExecRunResult result = DevOnlyExecEntry.runOnce(
                true, "LOCAL", "DEV_ONLY", "127.0.0.1", 3306, "mtx_rdp_dev_only", fixture.worker);
        assertEquals(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, result.kind());
        verify(fixture.tasks, never()).claim(anyString(), any());
    }

    private static Connection open(String url) {
        return open(url, "mtx_rdp_dev_only", false, false, false, false);
    }

    private static Connection open(
            String url, String catalog, boolean closed, boolean closedThrows, boolean catalogThrows, boolean metadataThrows) {
        return DevOnlyJdbcConnectionDouble.open(url, catalog, closed, closedThrows, catalogThrows, metadataThrows);
    }

    private static HarnessFixture fixture(Connection connection) {
        DevOnlyExecTaskStore tasks = org.mockito.Mockito.mock(DevOnlyExecTaskStore.class);
        when(tasks.executionConnection()).thenReturn(connection);
        when(tasks.claim(anyString(), any())).thenReturn(new com.mtx.rdp.core.exec.ExecClaimResult.None(true));
        DevOnlyExecWorker worker = new DevOnlyExecWorker(
                tasks,
                org.mockito.Mockito.mock(com.mtx.rdp.core.payload.RawPayloadStore.class),
                new com.mtx.rdp.pipeline.SinglePassPipeline(
                        (context, input) -> {
                            throw new IllegalStateException("不应进入 Pipeline");
                        },
                        (context, ingested) -> {
                            throw new IllegalStateException("不应进入 Pipeline");
                        },
                        (context, transformed) -> {
                            throw new IllegalStateException("不应进入 Pipeline");
                        },
                        (context, accepted) -> {
                            throw new IllegalStateException("不应进入 Pipeline");
                        }),
                reference -> null,
                "dev-only-exec",
                java.time.Clock.systemUTC());
        return new HarnessFixture(tasks, worker);
    }

    private record HarnessFixture(DevOnlyExecTaskStore tasks, DevOnlyExecWorker worker) {
    }
}
