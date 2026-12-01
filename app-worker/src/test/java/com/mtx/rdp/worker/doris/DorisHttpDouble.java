package com.mtx.rdp.worker.doris;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 本机 Stream Load 端点。只用于验收和 Pipeline 装配测试，不连接 Company Doris。
 */
public final class DorisHttpDouble implements AutoCloseable {

    private final ServerSocket server;

    private final Thread thread;

    private final AtomicInteger requests = new AtomicInteger();

    private final AtomicReference<String> body = new AtomicReference<>("");

    private DorisHttpDouble(int status, String responseBody) throws IOException {
        server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        thread = new Thread(() -> serve(status, responseBody), "doris-http-double");
        thread.setDaemon(true);
        thread.start();
    }

    public static DorisHttpDouble respond(int status, String body) throws IOException {
        return new DorisHttpDouble(status, body);
    }

    public int port() {
        return server.getLocalPort();
    }

    public int requests() {
        return requests.get();
    }

    public String body() {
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

    private void serve(int status, String responseBody) {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                requests.incrementAndGet();
                InputStream input = socket.getInputStream();
                OutputStream output = socket.getOutputStream();
                String headers = readHeaders(input);
                if (headers.toLowerCase().contains("expect: 100-continue")) {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                    body.set(new String(readBody(input, headers), StandardCharsets.UTF_8));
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
