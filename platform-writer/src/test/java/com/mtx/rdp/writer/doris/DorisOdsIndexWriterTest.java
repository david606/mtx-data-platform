package com.mtx.rdp.writer.doris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.core.ods.OdsRawMessage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class DorisOdsIndexWriterTest {

    private static final String PASSWORD = "index-secret";

    @Test
    void writesIndexFieldsOnceAndOmitsTheRawBody() throws Exception {
        byte[] payload = "甲\n\"é".getBytes(StandardCharsets.UTF_8);
        OdsRawMessage message = message(payload);
        try (LocalFe fe = LocalFe.respond(200, "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}")) {
            try (DorisOdsIndexWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.write(DorisOdsIndexRecord.fromMessage(message, OdsIngestionStatus.INDEXED.name()));
                assertInstanceOf(DorisWriteOutcome.Succeeded.class, outcome);
                assertEquals(message.ingestionId(), outcome.label());
                assertFalse(outcome.forbidsReplay());
            }
            assertEquals(1, fe.requests.get());
            assertTrue(fe.body.get().contains("\"ingestion_id\":\"" + message.ingestionId() + "\""));
            assertTrue(fe.body.get().contains("\"payload_sha256\":\"" + message.payloadSha256() + "\""));
            assertTrue(fe.body.get().contains("\"raw_payload_reference\":\"" + message.rawPayloadReference() + "\""));
            assertTrue(fe.headers.get().contains("/api/mtx_rdp/ods_raw_message_index/_stream_load"));
            assertFalse(fe.body.get().contains("甲"));
            assertFalse(fe.body.get().contains("payloadText"));
            assertFalse(fe.headers.get().contains(PASSWORD));
        }
    }

    @Test
    void unknownResultUsesTheSameLabelAndForbidsReplay() throws Exception {
        OdsRawMessage message = message("alpha".getBytes(StandardCharsets.UTF_8));
        try (LocalFe fe = LocalFe.respond(200, "{\"Status\":\"Publish Timeout\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}")) {
            try (DorisOdsIndexWriter writer = writer(fe)) {
                DorisWriteOutcome outcome = writer.write(DorisOdsIndexRecord.fromMessage(message, OdsIngestionStatus.INDEXED.name()));
                assertInstanceOf(DorisWriteOutcome.Unknown.class, outcome);
                assertTrue(outcome.forbidsReplay());
                assertEquals(message.ingestionId(), outcome.label());
            }
            assertEquals(1, fe.requests.get());
        }
    }

    private static DorisOdsIndexWriter writer(LocalFe fe) {
        return DorisOdsIndexWriter.open(new DorisWriterSettings(
                "127.0.0.1", fe.server.getLocalPort(), "mtx_rdp", "ods_raw_message_index",
                "ods_writer", PASSWORD, DorisWriterSettings.parseBackends("127.0.0.1:8040"),
                Duration.ofSeconds(2), 10));
    }

    private static OdsRawMessage message(byte[] payload) {
        return new OdsRawMessage(
                "pos", "msg-1", "evt-1", "store-1", "order.created",
                Instant.parse("2026-12-01T02:03:04.005Z"), OdsRawMessage.FORMAT_UTF8, payload);
    }

    private static final class LocalFe implements AutoCloseable {

        private final ServerSocket server;

        private final Thread thread;

        private final AtomicInteger requests = new AtomicInteger();

        private final AtomicReference<String> headers = new AtomicReference<>("");

        private final AtomicReference<String> body = new AtomicReference<>("");

        private LocalFe(int status, String responseBody) throws IOException {
            server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> serve(status, responseBody), "ods-index-fe");
            thread.setDaemon(true);
            thread.start();
        }

        private static LocalFe respond(int status, String body) throws IOException {
            return new LocalFe(status, body);
        }

        @Override
        public void close() throws IOException {
            server.close();
        }

        private void serve(int status, String responseBody) {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    requests.incrementAndGet();
                    InputStream input = socket.getInputStream();
                    OutputStream output = socket.getOutputStream();
                    String requestHeaders = readHeaders(input);
                    headers.set(requestHeaders);
                    if (requestHeaders.toLowerCase().contains("expect: 100-continue")) {
                        output.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                        output.flush();
                        body.set(new String(readBody(input, requestHeaders), StandardCharsets.UTF_8));
                    }
                    byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
                    String response = "HTTP/1.1 " + status + " OK\r\nContent-Length: " + payload.length
                            + "\r\nConnection: close\r\n\r\n";
                    output.write(response.getBytes(StandardCharsets.US_ASCII));
                    output.write(payload);
                    output.flush();
                } catch (IOException exception) {
                    return;
                }
            }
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
