package com.mtx.rdp.worker.doris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.connector.memory.InMemoryMessageConnector;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8StructureTransform;
import com.mtx.rdp.writer.doris.DorisStructuredRecordWriter;
import com.mtx.rdp.writer.doris.DorisWriterSettings;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DorisWriterPipelineTest {

    private static final String PASSWORD = "pipeline-secret";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DorisWriterConfiguration.class);

    @Test
    void disabledWriterIsNotCreated() {
        runner.run(context -> assertFalse(context.containsBean("dorisStructuredRecordWriter")));
    }

    @Test
    void enabledWriterDoesNotConnectDuringStartup() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200,
                "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}")) {
            runner.withPropertyValues(ready(fe.port(), "mtx_rdp")).run(context -> {
                assertTrue(context.containsBean("dorisStructuredRecordWriter"));
                assertEquals(0, fe.requests());
            });
            assertEquals(0, fe.requests());
        }
    }

    @Test
    void businessDatabasePreventsStartupWithoutConnecting() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, "{}")) {
            runner.withPropertyValues(ready(fe.port(), "trade_warehouse")).run(context -> {
                assertNotNull(context.getStartupFailure());
                assertFalse(context.getStartupFailure().getMessage().contains(PASSWORD));
                assertEquals(0, fe.requests());
            });
        }
    }

    @Test
    void pipelineUsesTheDorisWriterWithoutStoringTheText() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200,
                "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}")) {
            try (DorisStructuredRecordWriter writer = writer(fe.port())) {
                SinglePassPipeline pipeline = pipeline(writer);
                PipelineExecutionResult rejected = pipeline.execute(input("hello"));
                assertEquals(PipelineOutcome.QUALITY_REJECTED, rejected.outcome());
                assertEquals(0, fe.requests());

                PipelineExecutionResult succeeded = pipeline.execute(input("order=1"));
                assertEquals(PipelineOutcome.SUCCEEDED, succeeded.outcome());
                assertTrue(succeeded.detail().startsWith("doris:wr-"));
                assertEquals(1, fe.requests());
                assertTrue(fe.body().contains(succeeded.executionId()));
                assertTrue(fe.body().contains("\"structured_text_byte_length\":7"));
                assertFalse(fe.body().contains("order=1"));
            }
        }
    }

    @Test
    void pipelineStopsOnDefiniteFailureAndUnknown() throws Exception {
        try (DorisHttpDouble failed = DorisHttpDouble.respond(200,
                "{\"Status\":\"Fail\",\"NumberLoadedRows\":0,\"NumberFilteredRows\":1}");
                DorisHttpDouble unknown = DorisHttpDouble.respond(200,
                        "{\"Status\":\"Publish Timeout\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}")) {
            try (DorisStructuredRecordWriter failWriter = writer(failed.port());
                    DorisStructuredRecordWriter unknownWriter = writer(unknown.port())) {
                PipelineExecutionResult failure = pipeline(failWriter).execute(input("order=1"));
                PipelineExecutionResult unpublished = pipeline(unknownWriter).execute(input("order=1"));
                assertEquals(PipelineOutcome.WRITER_FAILED, failure.outcome());
                assertTrue(failure.detail().startsWith("DORIS_FAILED:"));
                assertEquals(PipelineOutcome.WRITER_FAILED, unpublished.outcome());
                assertTrue(unpublished.detail().startsWith("DORIS_UNKNOWN:"));
            }
            assertEquals(1, failed.requests());
            assertEquals(1, unknown.requests());
        }
    }

    private static SinglePassPipeline pipeline(DorisStructuredRecordWriter writer) {
        return new SinglePassPipeline(
                new InMemoryMessageConnector(), new Utf8StructureTransform(), new RequiredStructureCheck(), writer);
    }

    private static PipelineInput input(String text) {
        return new PipelineInput(text.getBytes(StandardCharsets.UTF_8), "store-a");
    }

    private static DorisStructuredRecordWriter writer(int port) {
        return DorisStructuredRecordWriter.open(new DorisWriterSettings(
                "127.0.0.1", port, "mtx_rdp", "pipeline_structured_record", "writer_user", PASSWORD,
                DorisWriterSettings.parseBackends("127.0.0.1:9"), Duration.ofSeconds(2), 10));
    }

    private static String[] ready(int port, String database) {
        return List.of(
                "mtx.rdp.doris.writer.enabled=true",
                "mtx.rdp.doris.writer.fe-host=127.0.0.1",
                "mtx.rdp.doris.writer.fe-http-port=" + port,
                "mtx.rdp.doris.writer.be-allowlist=127.0.0.1:9",
                "mtx.rdp.doris.writer.database=" + database,
                "mtx.rdp.doris.writer.table=pipeline_structured_record",
                "mtx.rdp.doris.writer.username=writer_user",
                "mtx.rdp.doris.writer.password=" + PASSWORD,
                "mtx.rdp.doris.writer.request-timeout=2s",
                "mtx.rdp.doris.writer.max-batch-rows=10").toArray(String[]::new);
    }
}
