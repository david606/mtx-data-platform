package com.mtx.rdp.worker.doris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.worker.doris.DorisWriterAcceptance.AcceptanceResult;
import com.mtx.rdp.worker.doris.DorisWriterAcceptance.Kind;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class DorisWriterAcceptanceTest {

    private static final String PASSWORD = "acceptance-secret";

    @Test
    void closedSwitchDoesNotConnect() throws Exception {
        try (DorisHttpDouble fe = success()) {
            AcceptanceResult result = DorisWriterAcceptance.run(environment(fe, "mtx_rdp", "false"));
            assertEquals(Kind.REFUSED, result.kind());
            assertEquals(2, result.exitCode());
            assertEquals(0, fe.requests());
            assertFalse(result.summary().contains(PASSWORD));
        }
    }

    @Test
    void businessDatabaseIsRefusedBeforeConnect() throws Exception {
        try (DorisHttpDouble fe = success()) {
            AcceptanceResult result = DorisWriterAcceptance.run(environment(fe, "trade_warehouse", "true"));
            assertEquals(Kind.REFUSED, result.kind());
            assertTrue(result.summary().contains("目标库不被允许"));
            assertEquals(0, fe.requests());
        }
    }

    @Test
    void devOnlyDatabaseIsRefusedBeforeConnect() throws Exception {
        try (DorisHttpDouble fe = success()) {
            AcceptanceResult result = DorisWriterAcceptance.run(environment(fe, "mtx_rdp_dev_only", "true"));
            assertEquals(Kind.REFUSED, result.kind());
            assertEquals(0, fe.requests());
        }
    }

    @Test
    void oneBatchCompletesAgainstAStreamLoadEndpoint() throws Exception {
        try (DorisHttpDouble fe = success()) {
            AcceptanceResult result = DorisWriterAcceptance.run(environment(fe, "mtx_rdp", "true"));
            assertEquals(Kind.COMPLETED, result.kind());
            assertEquals(0, result.exitCode());
            assertEquals(1, fe.requests());
            assertTrue(fe.body().contains("acc-1"));
            assertTrue(fe.body().contains("acc-2"));
            assertFalse(fe.body().contains("order=1"));
            assertFalse(result.summary().contains(PASSWORD));
        }
    }

    @Test
    void definiteFailureDoesNotSendASecondRequest() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200,
                "{\"Status\":\"Fail\",\"NumberLoadedRows\":0,\"NumberFilteredRows\":1}")) {
            AcceptanceResult result = DorisWriterAcceptance.run(environment(fe, "mtx_rdp", "true"));
            assertEquals(Kind.FAILED, result.kind());
            assertEquals(3, result.exitCode());
            assertFalse(result.summary().contains("未重放"));
            assertEquals(1, fe.requests());
        }
    }

    @Test
    void unknownResultStopsWithoutAnotherRequest() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200,
                "{\"Status\":\"Publish Timeout\",\"NumberLoadedRows\":2,\"NumberFilteredRows\":0}")) {
            AcceptanceResult result = DorisWriterAcceptance.run(environment(fe, "mtx_rdp", "true"));
            assertEquals(Kind.STOPPED, result.kind());
            assertEquals(4, result.exitCode());
            assertTrue(result.summary().contains("未重放"));
            assertEquals(1, fe.requests());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = DorisWriterAcceptance.ACCEPTANCE_FLAG, matches = "true")
    void companyDorisIsOptIn() {
        AcceptanceResult result = DorisWriterAcceptance.run(System.getenv());
        assertNotNull(result.summary());
        assertEquals(Kind.COMPLETED, result.kind());
    }

    private static DorisHttpDouble success() throws Exception {
        return DorisHttpDouble.respond(200, "{\"Status\":\"Success\",\"NumberLoadedRows\":2,\"NumberFilteredRows\":0}");
    }

    private static Map<String, String> environment(DorisHttpDouble fe, String database, String enabled) {
        Map<String, String> environment = new HashMap<>();
        environment.put(DorisWriterAcceptance.ACCEPTANCE_FLAG, enabled);
        environment.put(DorisWriterAcceptance.FE_HOST, "127.0.0.1");
        environment.put(DorisWriterAcceptance.FE_HTTP_PORT, Integer.toString(fe.port()));
        environment.put(DorisWriterAcceptance.DATABASE, database);
        environment.put(DorisWriterAcceptance.TABLE, "pipeline_structured_record");
        environment.put(DorisWriterAcceptance.USERNAME, "writer_user");
        environment.put(DorisWriterAcceptance.PASSWORD, PASSWORD);
        environment.put(DorisWriterAcceptance.BACKENDS, "127.0.0.1:9");
        environment.put(DorisWriterAcceptance.TIMEOUT, "2s");
        return environment;
    }
}
