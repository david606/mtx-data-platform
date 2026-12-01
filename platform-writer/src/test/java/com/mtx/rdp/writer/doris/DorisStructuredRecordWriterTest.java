package com.mtx.rdp.writer.doris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DorisStructuredRecordWriterTest {

    private static final String PASSWORD = "s3cret-value";

    private static final String ORDER_SHA256 = "1e1b4281d64b642cac2c6f54536a79c61fd943e8acbd7e78d7b4c41ae13dd1b8";

    private static final String ACCEPTED_AT = "2026-12-01 02:03:04.005";

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T02:03:04.005Z"), ZoneOffset.UTC);

    private static final String SUCCESS = "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}";

    @Test
    void writesOneRecordAndDoesNotConnectUntilWrite() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200, SUCCESS)) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                assertEquals(0, fe.requests());
                WriteResult result = writer.write(PipelineExecutionContext.create(), payload("store-a", "order=1"));
                assertInstanceOf(WriteResult.Accepted.class, result);
                assertTrue(((WriteResult.Accepted) result).receipt().startsWith("doris:wr-"));
            }
            assertEquals(1, fe.requests());
            assertTrue(fe.headers().contains("strip_outer_array: true"));
            assertTrue(fe.headers().contains("/api/mtx_rdp/pipeline_structured_record/_stream_load"));
            assertFalse(fe.headers().contains(PASSWORD));
        }
    }

    @Test
    void writesABatchInOneRequest() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200,
                "{\"Status\":\"Success\",\"NumberLoadedRows\":2,\"NumberFilteredRows\":0}")) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.writeBatch("batch-1", List.of(
                        row("exec-1", "store-a", "order=1"),
                        row("exec-2", "store-b", "order=2")));
                assertInstanceOf(DorisWriteOutcome.Succeeded.class, outcome);
                assertEquals(2, ((DorisWriteOutcome.Succeeded) outcome).loadedRows());
                assertFalse(outcome.forbidsReplay());
            }
            assertEquals(1, fe.requests());
            assertTrue(fe.body().contains("exec-1"));
            assertTrue(fe.body().contains("exec-2"));
            assertTrue(fe.body().startsWith("["));
        }
    }

    @Test
    void mapsFieldsAndConvertsTypesWithoutThePayloadBody() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200, SUCCESS)) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.writeBatch("map-1", List.of(row("exec-1", "a\"b", "order=1")));
                assertInstanceOf(DorisWriteOutcome.Succeeded.class, outcome);
            }
            String body = fe.body();
            assertTrue(body.contains("\"execution_id\":\"exec-1\""));
            assertTrue(body.contains("\"source_name\":\"a\\\"b\""));
            assertTrue(body.contains("\"structured_text_byte_length\":7"));
            assertTrue(body.contains("\"structured_text_sha256\":\"" + ORDER_SHA256 + "\""));
            assertTrue(body.contains("\"accepted_at\":\"" + ACCEPTED_AT + "\""));
            assertFalse(body.contains("order=1"));
            assertFalse(body.contains("RAW_SHOULD_NOT_APPEAR"));
            assertFalse(body.contains("\"structured_text\":"));
            assertFalse(body.contains("rawPayload"));
        }
    }

    @Test
    void convertsUtf8ByteLengthWithoutWritingTheText() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200, SUCCESS)) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                writer.writeBatch("map-2", List.of(row("exec-2", "store-a", "é")));
            }
            assertTrue(fe.body().contains("\"structured_text_byte_length\":2"));
            assertTrue(fe.body().contains("4a99557e4033c3539de2eb65472017cad5f9557f7a0625a09f1c3f6e2ba69c4c"));
            assertFalse(fe.body().contains("é"));
        }
    }

    @Test
    void definiteFailureKeepsThePasswordOutOfTheDetail() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200,
                "{\"Status\":\"Fail\",\"Message\":\"bad s3cret-value\",\"NumberLoadedRows\":0,\"NumberFilteredRows\":1}")) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.writeBatch("fail-1", List.of(row("exec-1", "store-a", "order=1")));
                WriteResult stage = writer.write(PipelineExecutionContext.create(), payload("store-a", "order=1"));
                assertInstanceOf(DorisWriteOutcome.Failed.class, outcome);
                assertFalse(outcome.forbidsReplay());
                assertFalse(outcome.toString().contains(PASSWORD));
                assertTrue(((WriteResult.Failed) stage).detail().startsWith(DorisStructuredRecordWriter.FAILED_PREFIX));
                assertFalse(stage.toString().contains(PASSWORD));
                assertFalse(DorisStructuredRecordWriter.forbidsReplay(stage));
            }
            assertEquals(2, fe.requests());
        }
    }

    @Test
    void networkTimeoutIsUnknownAndIsNotReplayed() throws Exception {
        try (LocalDoris fe = LocalDoris.stall()) {
            try (DorisStructuredRecordWriter writer = writer(fe, Duration.ofMillis(300), 10)) {
                WriteResult stage = writer.write(PipelineExecutionContext.create(), payload("store-a", "order=1"));
                assertInstanceOf(WriteResult.Failed.class, stage);
                assertTrue(((WriteResult.Failed) stage).detail().startsWith(DorisStructuredRecordWriter.UNKNOWN_PREFIX));
                assertTrue(((WriteResult.Failed) stage).detail().contains("请求超时，结果未知"));
                assertTrue(DorisStructuredRecordWriter.forbidsReplay(stage));
            }
            assertEquals(1, fe.requests());
        }
    }

    @Test
    void publishTimeoutAndLabelConflictAreUnknown() throws Exception {
        try (LocalDoris publish = LocalDoris.respond(200,
                "{\"Status\":\"Publish Timeout\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}");
                LocalDoris label = LocalDoris.respond(200,
                        "{\"Status\":\"Label Already Exists\",\"NumberLoadedRows\":0,\"NumberFilteredRows\":0}")) {
            try (DorisStructuredRecordWriter first = writer(publish);
                    DorisStructuredRecordWriter second = writer(label)) {
                DorisWriteOutcome published = first.writeBatch("pub-1", List.of(row("exec-1", "store-a", "order=1")));
                DorisWriteOutcome exists = second.writeBatch("label-1", List.of(row("exec-1", "store-a", "order=1")));
                assertTrue(published.forbidsReplay());
                assertTrue(exists.forbidsReplay());
                assertTrue(published.toString().contains("Publish Timeout"));
                assertTrue(exists.toString().contains("Label Already Exists"));
            }
            assertEquals(1, publish.requests());
            assertEquals(1, label.requests());
        }
    }

    @Test
    void brokenConnectionIsUnknownAndIsNotReplayed() throws Exception {
        try (LocalDoris fe = LocalDoris.drop()) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.writeBatch("drop-1", List.of(row("exec-1", "store-a", "order=1")));
                assertInstanceOf(DorisWriteOutcome.Unknown.class, outcome);
                assertEquals("传输中断，结果未知", ((DorisWriteOutcome.Unknown) outcome).detail());
                assertTrue(outcome.forbidsReplay());
            }
            assertEquals(1, fe.requests());
        }
    }

    @Test
    void partialLoadForbidsReplay() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200,
                "{\"Status\":\"Success\",\"Message\":\"s3cret-value\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":1}")) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.writeBatch("part-1", List.of(
                        row("exec-1", "store-a", "order=1"),
                        row("exec-2", "store-b", "order=2")));
                assertInstanceOf(DorisWriteOutcome.Partial.class, outcome);
                assertTrue(outcome.forbidsReplay());
                assertFalse(outcome.toString().contains(PASSWORD));
                WriteResult stage = writer.write(PipelineExecutionContext.create(), payload("store-a", "order=1"));
                assertTrue(((WriteResult.Failed) stage).detail().startsWith(DorisStructuredRecordWriter.PARTIAL_PREFIX));
                assertTrue(DorisStructuredRecordWriter.forbidsReplay(stage));
            }
            assertEquals(2, fe.requests());
        }
    }

    @Test
    void closedWriterDoesNotSend() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200, SUCCESS)) {
            DorisStructuredRecordWriter writer = writer(fe);
            writer.close();
            writer.close();
            DorisWriteOutcome outcome = writer.writeBatch("closed-1", List.of(row("exec-1", "store-a", "order=1")));
            assertInstanceOf(DorisWriteOutcome.Failed.class, outcome);
            assertEquals("写入器已关闭", ((DorisWriteOutcome.Failed) outcome).detail());
            assertEquals(0, fe.requests());
        }
    }

    @Test
    void connectionRefusedIsDefiniteFailure() {
        DorisWriterSettings settings = new DorisWriterSettings(
                "127.0.0.1", 1, "mtx_rdp", "pipeline_structured_record", "writer_user", PASSWORD,
                List.of(new DorisBackend("127.0.0.1", 9)), Duration.ofMillis(500), 10);
        try (DorisStructuredRecordWriter writer = DorisStructuredRecordWriter.open(settings, CLOCK)) {
            DorisWriteOutcome outcome = writer.writeBatch("refused-1", List.of(row("exec-1", "store-a", "order=1")));
            assertInstanceOf(DorisWriteOutcome.Failed.class, outcome);
            assertEquals("连接未建立", ((DorisWriteOutcome.Failed) outcome).detail());
            assertFalse(outcome.forbidsReplay());
            assertFalse(outcome.toString().contains(PASSWORD));
        }
    }

    @Test
    void invalidBatchDoesNotSend() throws Exception {
        try (LocalDoris fe = LocalDoris.respond(200, SUCCESS)) {
            try (DorisStructuredRecordWriter writer = writer(fe, Duration.ofSeconds(1), 1)) {
                assertInstanceOf(DorisWriteOutcome.Failed.class,
                        writer.writeBatch("bad label", List.of(row("exec-1", "store-a", "order=1"))));
                assertInstanceOf(DorisWriteOutcome.Failed.class, writer.writeBatch("empty-1", List.of()));
                assertInstanceOf(DorisWriteOutcome.Failed.class, writer.writeBatch("dup-1", List.of(
                        row("exec-1", "store-a", "order=1"),
                        row("exec-1", "store-b", "order=2"))));
                assertInstanceOf(DorisWriteOutcome.Failed.class, writer.writeBatch("over-1", List.of(
                        row("exec-1", "store-a", "order=1"),
                        row("exec-2", "store-b", "order=2"))));
                WriteResult missing = writer.write(null, payload("store-a", "order=1"));
                assertTrue(((WriteResult.Failed) missing).detail().contains("写入输入不完整"));
            }
            assertEquals(0, fe.requests());
        }
    }

    @Test
    void redirectStaysInsideTheBackendAllowlist() throws Exception {
        try (LocalDoris be = LocalDoris.respond(200, SUCCESS);
                LocalDoris fe = LocalDoris.redirect("http://leak:" + PASSWORD + "@127.0.0.1:" + be.port()
                        + "/api/mtx_rdp/pipeline_structured_record/_stream_load")) {
            try (DorisStructuredRecordWriter writer = writer(fe, Duration.ofSeconds(2), 10,
                    new DorisBackend("127.0.0.1", be.port()))) {
                DorisWriteOutcome outcome = writer.writeBatch("redir-1", List.of(row("exec-1", "store-a", "order=1")));
                assertInstanceOf(DorisWriteOutcome.Succeeded.class, outcome);
            }
            assertEquals(1, fe.requests());
            assertEquals(1, be.requests());
            assertTrue(be.headers().contains("Authorization:"));
            assertFalse(be.headers().contains(PASSWORD));
            assertFalse(be.headers().contains("leak:"));
        }
    }

    @Test
    void redirectOutsideTheAllowlistIsNotFollowed() throws Exception {
        try (LocalDoris evil = LocalDoris.respond(200, SUCCESS);
                LocalDoris fe = LocalDoris.redirect("http://leak:" + PASSWORD + "@127.0.0.1:" + evil.port()
                        + "/api/mtx_rdp/pipeline_structured_record/_stream_load")) {
            try (DorisStructuredRecordWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.writeBatch("redir-2", List.of(row("exec-1", "store-a", "order=1")));
                assertInstanceOf(DorisWriteOutcome.Failed.class, outcome);
                assertEquals("Doris 重定向目标不在配置的 BE 范围内", ((DorisWriteOutcome.Failed) outcome).detail());
                assertFalse(outcome.toString().contains(PASSWORD));
            }
            assertEquals(0, evil.requests());
        }
    }

    @Test
    void settingsRejectBusinessAndDevOnlyDatabases() {
        assertThrows(IllegalArgumentException.class, () -> settings("trade_warehouse"));
        assertThrows(IllegalArgumentException.class, () -> settings("mtx_rdp_dev_only"));
        assertThrows(IllegalArgumentException.class, () -> settings("mysql"));
        assertThrows(IllegalArgumentException.class,
                () -> new DorisWriterSettings("127.0.0.1", 8030, "mtx_rdp", "pipeline_structured_record", "root",
                        PASSWORD, List.of(new DorisBackend("127.0.0.1", 8040)), Duration.ofSeconds(30), 10));
        assertFalse(settings("mtx_rdp").toString().contains(PASSWORD));
        TransformedPayload longSource = new TransformedPayload(
                "order=1".getBytes(StandardCharsets.UTF_8), "x".repeat(129), "order=1");
        assertThrows(IllegalArgumentException.class,
                () -> DorisStructuredRecord.fromPayload("exec-1", longSource, CLOCK.instant()));
    }

    private static DorisStructuredRecordWriter writer(LocalDoris fe, DorisBackend... backends) {
        return writer(fe, Duration.ofSeconds(2), 10, backends);
    }

    private static DorisStructuredRecordWriter writer(
            LocalDoris fe, Duration timeout, int maxBatch, DorisBackend... backends) {
        List<DorisBackend> allowed = backends.length == 0
                ? List.of(new DorisBackend("127.0.0.1", 9))
                : List.of(backends);
        return DorisStructuredRecordWriter.open(new DorisWriterSettings(
                "127.0.0.1", fe.port(), "mtx_rdp", "pipeline_structured_record", "writer_user", PASSWORD,
                allowed, timeout, maxBatch), CLOCK);
    }

    private static DorisWriterSettings settings(String database) {
        return new DorisWriterSettings(
                "127.0.0.1", 8030, database, "pipeline_structured_record", "writer_user", PASSWORD,
                DorisWriterSettings.parseBackends("127.0.0.1:8040"), Duration.ofSeconds(30), 500);
    }

    private static DorisStructuredRecord row(String executionId, String sourceName, String text) {
        return DorisStructuredRecord.fromPayload(executionId, payload(sourceName, text), CLOCK.instant());
    }

    private static TransformedPayload payload(String sourceName, String text) {
        return new TransformedPayload(("RAW_SHOULD_NOT_APPEAR:" + text).getBytes(StandardCharsets.UTF_8), sourceName, text);
    }

    private static final class LocalDoris implements AutoCloseable {

        private final ServerSocket server;

        private final Thread thread;

        private final AtomicInteger requests = new AtomicInteger();

        private final AtomicReference<String> headers = new AtomicReference<>("");

        private final AtomicReference<String> body = new AtomicReference<>("");

        private LocalDoris(int status, String responseBody, String location, boolean stall, boolean drop) throws IOException {
            server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> serve(status, responseBody, location, stall, drop), "doris-writer-test");
            thread.setDaemon(true);
            thread.start();
        }

        static LocalDoris respond(int status, String body) throws IOException {
            return new LocalDoris(status, body, null, false, false);
        }

        static LocalDoris redirect(String location) throws IOException {
            return new LocalDoris(307, "", location, false, false);
        }

        static LocalDoris stall() throws IOException {
            return new LocalDoris(200, "", null, true, false);
        }

        static LocalDoris drop() throws IOException {
            return new LocalDoris(200, "", null, false, true);
        }

        int port() {
            return server.getLocalPort();
        }

        int requests() {
            return requests.get();
        }

        String headers() {
            return headers.get();
        }

        String body() {
            return body.get();
        }

        @Override
        public void close() throws IOException {
            server.close();
            try {
                thread.join(2000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }

        private void serve(int status, String responseBody, String location, boolean stall, boolean drop) {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    requests.incrementAndGet();
                    handle(socket, status, responseBody, location, stall, drop);
                } catch (IOException exception) {
                    return;
                }
            }
        }

        private void handle(Socket socket, int status, String responseBody, String location, boolean stall, boolean drop)
                throws IOException {
            InputStream input = socket.getInputStream();
            OutputStream output = socket.getOutputStream();
            String requestHeaders = readHeaders(input);
            headers.set(requestHeaders);
            if (requestHeaders.toLowerCase().contains("expect: 100-continue")) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                output.flush();
                body.set(new String(readBody(input, requestHeaders), StandardCharsets.UTF_8));
            }
            if (stall) {
                socket.setSoTimeout(2000);
                input.read();
                return;
            }
            if (drop) {
                return;
            }
            byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
            String reason = status == 307 ? "Temporary Redirect" : "OK";
            StringBuilder response = new StringBuilder();
            response.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
            if (location != null) {
                response.append("Location: ").append(location).append("\r\n");
            }
            response.append("Content-Length: ").append(payload.length).append("\r\n");
            response.append("Connection: close\r\n\r\n");
            output.write(response.toString().getBytes(StandardCharsets.US_ASCII));
            output.write(payload);
            output.flush();
        }

        private static String readHeaders(InputStream input) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            int matched = 0;
            byte[] marker = {'\r', '\n', '\r', '\n'};
            while (matched < marker.length) {
                int value = input.read();
                if (value < 0) {
                    break;
                }
                buffer.write(value);
                matched = value == marker[matched] ? matched + 1 : (value == '\r' ? 1 : 0);
            }
            return buffer.toString(StandardCharsets.ISO_8859_1);
        }

        private static byte[] readBody(InputStream input, String headers) throws IOException {
            int length = 0;
            for (String line : headers.split("\r\n")) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    length = Integer.parseInt(line.substring("content-length:".length()).trim());
                }
            }
            byte[] body = new byte[length];
            int offset = 0;
            while (offset < length) {
                int read = input.read(body, offset, length - offset);
                if (read < 0) {
                    break;
                }
                offset += read;
            }
            return body;
        }
    }
}
