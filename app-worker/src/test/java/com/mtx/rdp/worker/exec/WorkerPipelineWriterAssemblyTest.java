package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.consumption.ConsumptionDisposition;
import com.mtx.rdp.core.consumption.ConsumptionHandling;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;
import com.mtx.rdp.worker.doris.DorisHttpDouble;
import com.mtx.rdp.worker.exec.WorkerTaskExecutionConfiguration.ConnectionOpener;
import com.mtx.rdp.worker.kafka.WorkerKafkaConsumption;
import com.mtx.rdp.worker.kafka.WorkerKafkaConsumptionConfiguration;
import com.mtx.rdp.worker.kafka.WorkerKafkaConsumptionConfiguration.ByteConsumerOpener;
import com.mtx.rdp.writer.doris.DorisStructuredRecordWriter;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class WorkerPipelineWriterAssemblyTest {

    private static final String PASSWORD = "assembly-secret";

    private static final String SUCCESS = "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}";

    private final ApplicationContextRunner kafka = new ApplicationContextRunner()
            .withUserConfiguration(WorkerKafkaConsumptionConfiguration.class);

    private final ApplicationContextRunner execution = new ApplicationContextRunner()
            .withUserConfiguration(WorkerTaskExecutionConfiguration.class);

    @Test
    void disabledWriterStaysInMemoryAndDoesNotOpenDoris() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, SUCCESS)) {
            AtomicInteger commits = new AtomicInteger();
            kafka.withBean(ByteConsumerOpener.class, () -> properties -> consumer(commits, "order=1"))
                    .withPropertyValues(kafkaProperties())
                    .run(context -> {
                        assertInstanceOf(InMemoryRecordWriter.class, context.getBean(WriterStage.class));
                        assertFalse(context.containsBean("dorisStructuredRecordWriter"));
                        ConsumptionHandling handling = context.getBean(WorkerKafkaConsumption.class).pollOnce().get(0);
                        assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, handling.disposition());
                        assertTrue(handling.detail().startsWith("memory:"));
                        assertEquals(0, commits.get());
                        assertEquals(0, fe.requests());
                    });
        }
    }

    @Test
    void enabledWriterIsUsedByTheKafkaPipelineOnce() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, SUCCESS)) {
            AtomicInteger commits = new AtomicInteger();
            kafka.withBean(ByteConsumerOpener.class, () -> properties -> consumer(commits, "order=1"))
                    .withPropertyValues(dorisProperties(fe.port(), kafkaProperties()))
                    .run(context -> {
                        assertInstanceOf(DorisStructuredRecordWriter.class, context.getBean(WriterStage.class));
                        assertFalse(context.containsBean("inMemoryRecordWriter"));
                        ConsumptionHandling handling = context.getBean(WorkerKafkaConsumption.class).pollOnce().get(0);
                        assertEquals(ConsumptionDisposition.PIPELINE_SUCCEEDED, handling.disposition());
                        assertTrue(handling.detail().startsWith("doris:wr-"));
                        assertEquals(0, commits.get());
                        assertEquals(1, fe.requests());
                        assertFalse(fe.body().contains("order=1"));
                    });
        }
    }

    @Test
    void incompleteDorisConfigurationFailsStartup() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, SUCCESS)) {
            AtomicInteger opens = new AtomicInteger();
            kafka.withBean(ByteConsumerOpener.class, () -> properties -> {
                        opens.incrementAndGet();
                        return consumer(new AtomicInteger(), "order=1");
                    })
                    .withPropertyValues(withoutPassword(dorisProperties(fe.port(), kafkaProperties())))
                    .run(context -> assertTrue(failureText(context.getStartupFailure()).contains("Doris Writer 配置不完整")));
            assertEquals(0, opens.get());
            assertEquals(0, fe.requests());
        }
    }

    @Test
    void qualityRejectionDoesNotCallDoris() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, SUCCESS)) {
            kafka.withBean(ByteConsumerOpener.class, () -> properties -> consumer(new AtomicInteger(), "hello"))
                    .withPropertyValues(dorisProperties(fe.port(), kafkaProperties()))
                    .run(context -> {
                        ConsumptionHandling handling = context.getBean(WorkerKafkaConsumption.class).pollOnce().get(0);
                        assertEquals(ConsumptionDisposition.PIPELINE_REJECTED, handling.disposition());
                        assertEquals(0, fe.requests());
                    });
        }
    }

    @Test
    void definiteFailureDoesNotFallBackToMemory() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200,
                "{\"Status\":\"Fail\",\"NumberLoadedRows\":0,\"NumberFilteredRows\":1}")) {
            kafka.withBean(ByteConsumerOpener.class, () -> properties -> consumer(new AtomicInteger(), "order=1"))
                    .withPropertyValues(dorisProperties(fe.port(), kafkaProperties()))
                    .run(context -> {
                        ConsumptionHandling handling = context.getBean(WorkerKafkaConsumption.class).pollOnce().get(0);
                        assertEquals(ConsumptionDisposition.PIPELINE_FAILED, handling.disposition());
                        assertTrue(handling.detail().startsWith("DORIS_FAILED:"));
                        assertFalse(handling.detail().startsWith("memory:"));
                        assertFalse(DorisStructuredRecordWriter.forbidsReplay(WriteResult.failed(handling.detail())));
                        assertEquals(1, fe.requests());
                    });
        }
    }

    @Test
    void unknownAndPartialAreNotReplayed() throws Exception {
        try (DorisHttpDouble unknown = DorisHttpDouble.respond(200,
                "{\"Status\":\"Publish Timeout\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}");
                DorisHttpDouble partial = DorisHttpDouble.respond(200,
                        "{\"Status\":\"Success\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":1}")) {
            assertKafkaFailure(unknown, "DORIS_UNKNOWN:");
            assertKafkaFailure(partial, "DORIS_PARTIAL:");
        }
    }

    @Test
    void contextCloseReleasesTheDorisWriter() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, SUCCESS)) {
            AtomicReference<DorisStructuredRecordWriter> writer = new AtomicReference<>();
            kafka.withBean(ByteConsumerOpener.class, () -> properties -> consumer(new AtomicInteger(), "order=1"))
                    .withPropertyValues(dorisProperties(fe.port(), kafkaProperties()))
                    .run(context -> {
                        writer.set(context.getBean(DorisStructuredRecordWriter.class));
                        context.getBean(WorkerKafkaConsumption.class).pollOnce();
                        assertEquals(1, fe.requests());
                    });
            WriteResult closed = writer.get().write(
                    PipelineExecutionContext.create(),
                    new TransformedPayload("order=1".getBytes(StandardCharsets.UTF_8), "store-a", "order=1"));
            assertTrue(((WriteResult.Failed) closed).detail().contains("写入器已关闭"));
            assertEquals(1, fe.requests());
        }
    }

    @Test
    void devOnlyMemoryCompletionKeepsAttemptSemantics() {
        TaskScript script = new TaskScript("order=1".getBytes(StandardCharsets.UTF_8));
        execution.withBean(ConnectionOpener.class, () -> properties -> script.open())
                .withPropertyValues(executionProperties())
                .run(context -> {
                    assertInstanceOf(InMemoryRecordWriter.class, context.getBean(WriterStage.class));
                    awaitTrue(() -> "SUCCEEDED".equals(script.taskStatus.get()), script);
                });
        assertEquals(1, script.completes.get());
        assertEquals("SUCCEEDED", script.attemptOutcome.get());
        assertEquals("SUCCEEDED", script.pipelineOutcome.get());
        assertTrue(script.locks.get() >= 1);
    }

    @Test
    void devOnlyQualityRejectionDoesNotCallDoris() throws Exception {
        try (DorisHttpDouble fe = DorisHttpDouble.respond(200, SUCCESS)) {
            TaskScript script = new TaskScript("hello".getBytes(StandardCharsets.UTF_8));
            execution.withBean(ConnectionOpener.class, () -> properties -> script.open())
                    .withPropertyValues(dorisProperties(fe.port(), executionProperties()))
                    .run(context -> awaitTrue(() -> "QUALITY_REJECTED".equals(script.pipelineOutcome.get()), script));
            assertEquals(0, fe.requests());
            assertEquals("FAILED", script.taskStatus.get());
            assertEquals(1, script.completes.get());
        }
    }

    @Test
    void devOnlyDorisOutcomesStayOnTheExistingCompletionPath() throws Exception {
        try (DorisHttpDouble success = DorisHttpDouble.respond(200, SUCCESS);
                DorisHttpDouble failed = DorisHttpDouble.respond(200,
                        "{\"Status\":\"Fail\",\"NumberLoadedRows\":0,\"NumberFilteredRows\":1}");
                DorisHttpDouble unknown = DorisHttpDouble.respond(200,
                        "{\"Status\":\"Publish Timeout\",\"NumberLoadedRows\":1,\"NumberFilteredRows\":0}")) {
            assertDevOnly(success, "SUCCEEDED", "SUCCEEDED", 1);
            assertDevOnly(failed, "FAILED", "WRITER_FAILED", 1);
            assertDevOnly(unknown, "FAILED", "WRITER_FAILED", 1);
            assertEquals(1, success.requests());
            assertEquals(1, failed.requests());
            assertEquals(1, unknown.requests());
        }
    }

    private void assertKafkaFailure(DorisHttpDouble fe, String prefix) {
        kafka.withBean(ByteConsumerOpener.class, () -> properties -> consumer(new AtomicInteger(), "order=1"))
                .withPropertyValues(dorisProperties(fe.port(), kafkaProperties()))
                .run(context -> {
                    ConsumptionHandling handling = context.getBean(WorkerKafkaConsumption.class).pollOnce().get(0);
                    assertEquals(ConsumptionDisposition.PIPELINE_FAILED, handling.disposition());
                    assertTrue(handling.detail().startsWith(prefix));
                    assertTrue(DorisStructuredRecordWriter.forbidsReplay(WriteResult.failed(handling.detail())));
                    assertFalse(handling.detail().contains(PASSWORD));
                    assertEquals(1, fe.requests());
                });
    }

    private void assertDevOnly(DorisHttpDouble fe, String taskStatus, String pipelineOutcome, int requests) {
        TaskScript script = new TaskScript("order=1".getBytes(StandardCharsets.UTF_8));
        execution.withBean(ConnectionOpener.class, () -> properties -> script.open())
                .withPropertyValues(dorisProperties(fe.port(), executionProperties()))
                .run(context -> awaitTrue(() -> taskStatus.equals(script.taskStatus.get()), script));
        assertEquals(taskStatus, script.attemptOutcome.get());
        assertEquals(pipelineOutcome, script.pipelineOutcome.get());
        assertEquals(1, script.completes.get());
        assertEquals(requests, fe.requests());
        if ("WRITER_FAILED".equals(pipelineOutcome)) {
            assertTrue(script.failureDetail.get().startsWith("DORIS_"));
            assertFalse(script.failureDetail.get().contains(PASSWORD));
        }
    }

    private static String[] kafkaProperties() {
        return new String[] {
                "mtx.rdp.kafka.consumer.enabled=true",
                "mtx.rdp.kafka.consumer.bootstrap-servers=127.0.0.1:1",
                "mtx.rdp.kafka.consumer.topic=mtx.raw",
                "mtx.rdp.kafka.consumer.group-id=mtx-rdp-test",
                "mtx.rdp.kafka.consumer.source-name=store-a"
        };
    }

    private static String[] executionProperties() {
        return new String[] {
                "mtx.rdp.exec.enabled=true",
                "mtx.rdp.exec.placement=LOCAL",
                "mtx.rdp.exec.scope=DEV_ONLY",
                "mtx.rdp.exec.host=127.0.0.1",
                "mtx.rdp.exec.port=3306",
                "mtx.rdp.exec.database=mtx_rdp_dev_only",
                "mtx.rdp.exec.user=mtx_rdp_dev",
                "mtx.rdp.exec.password=not-the-real-password",
                "mtx.rdp.exec.idle-interval=1h"
        };
    }

    private static String[] dorisProperties(int port, String[] base) {
        String[] values = new String[base.length + 10];
        System.arraycopy(base, 0, values, 0, base.length);
        values[base.length] = "mtx.rdp.doris.writer.enabled=true";
        values[base.length + 1] = "mtx.rdp.doris.writer.fe-host=127.0.0.1";
        values[base.length + 2] = "mtx.rdp.doris.writer.fe-http-port=" + port;
        values[base.length + 3] = "mtx.rdp.doris.writer.be-allowlist=127.0.0.1:9";
        values[base.length + 4] = "mtx.rdp.doris.writer.database=mtx_rdp";
        values[base.length + 5] = "mtx.rdp.doris.writer.table=pipeline_structured_record";
        values[base.length + 6] = "mtx.rdp.doris.writer.username=writer_user";
        values[base.length + 7] = "mtx.rdp.doris.writer.password=" + PASSWORD;
        values[base.length + 8] = "mtx.rdp.doris.writer.request-timeout=2s";
        values[base.length + 9] = "mtx.rdp.doris.writer.max-batch-rows=10";
        return values;
    }

    private static String[] withoutPassword(String[] values) {
        String[] copy = values.clone();
        for (int index = 0; index < copy.length; index++) {
            if (copy[index].startsWith("mtx.rdp.doris.writer.password=")) {
                copy[index] = "mtx.rdp.doris.writer.password=";
            }
        }
        return copy;
    }

    private static String failureText(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure;
        while (current != null) {
            if (current.getMessage() != null) {
                text.append(current.getMessage());
            }
            current = current.getCause();
        }
        return text.toString();
    }

    private static void awaitTrue(BooleanSupplier condition, TaskScript script) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("条件没有在时限内成立 status=" + script.taskStatus.get()
                + " pipeline=" + script.pipelineOutcome.get());
    }

    @SuppressWarnings("unchecked")
    private static Consumer<byte[], byte[]> consumer(AtomicInteger commits, String text) {
        byte[] value = text.getBytes(StandardCharsets.UTF_8);
        ConsumerRecord<byte[], byte[]> record = new ConsumerRecord<>("mtx.raw", 0, 0, new byte[] {1}, value);
        ConsumerRecords<byte[], byte[]> batch = new ConsumerRecords<>(
                Map.of(new TopicPartition("mtx.raw", 0), List.of(record)));
        AtomicInteger polls = new AtomicInteger();
        return (Consumer<byte[], byte[]>) Proxy.newProxyInstance(
                Consumer.class.getClassLoader(),
                new Class<?>[] {Consumer.class},
                (proxy, method, args) -> {
                    if (method.getName().startsWith("commit")) {
                        commits.incrementAndGet();
                        return null;
                    }
                    return switch (method.getName()) {
                        case "poll" -> polls.getAndIncrement() == 0 ? batch : ConsumerRecords.empty();
                        case "subscribe", "close" -> null;
                        default -> defaultValue(method.getReturnType());
                    };
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type.equals(boolean.class)) {
            return false;
        }
        if (type.equals(int.class)) {
            return 0;
        }
        if (type.equals(long.class)) {
            return 0L;
        }
        return null;
    }

    private static final class TaskScript {

        private final byte[] payload;

        private final byte[] sha256;

        private final RawPayloadRef taskId = RawPayloadRef.generate();

        private final RawPayloadRef payloadRef = RawPayloadRef.generate();

        private final AtomicInteger locks = new AtomicInteger();

        private final AtomicInteger completes = new AtomicInteger();

        private final AtomicReference<String> taskStatus = new AtomicReference<>();

        private final AtomicReference<String> failureDetail = new AtomicReference<>();

        private final AtomicReference<String> attemptOutcome = new AtomicReference<>();

        private final AtomicReference<String> pipelineOutcome = new AtomicReference<>();

        private final List<String> sql = new CopyOnWriteArrayList<>();

        private TaskScript(byte[] payload) {
            this.payload = payload;
            try {
                sha256 = MessageDigest.getInstance("SHA-256").digest(payload);
            } catch (Exception exception) {
                throw new IllegalStateException("SHA-256 不可用", exception);
            }
        }

        private Connection open() {
            AtomicBoolean autoCommit = new AtomicBoolean(true);
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "isClosed" -> false;
                            case "getCatalog" -> "mtx_rdp_dev_only";
                            case "getMetaData" -> DevOnlyJdbcConnectionDouble.open(
                                    "jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only").getMetaData();
                            case "getAutoCommit" -> autoCommit.get();
                            case "setAutoCommit" -> {
                                autoCommit.set((Boolean) args[0]);
                                yield null;
                            }
                            case "prepareStatement" -> statement((String) args[0]);
                            case "commit", "rollback", "close" -> null;
                            default -> {
                                sql.add("CONNECTION " + method.getName());
                                throw new UnsupportedOperationException(method.getName());
                            }
                        };
                    });
        }

        private PreparedStatement statement(String text) {
            sql.add(text);
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[] {PreparedStatement.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "setQueryTimeout", "setBytes", "setTimestamp", "setNull", "setInt", "close" -> null;
                            case "setString" -> {
                                capture((Integer) args[0], (String) args[1], text);
                                yield null;
                            }
                            case "executeUpdate" -> {
                                if (text.contains("finished_at") && text.contains("dev_only_exec_task")) {
                                    completes.incrementAndGet();
                                }
                                yield 1;
                            }
                            case "executeQuery" -> query(text);
                            default -> {
                                sql.add("STATEMENT " + method.getName());
                                throw new UnsupportedOperationException(method.getName());
                            }
                        };
                    });
        }

        private void capture(int index, String value, String text) {
            if (text.contains("dev_only_exec_task") && text.contains("finished_at")) {
                if (index == 1) {
                    taskStatus.set(value);
                }
                if (index == 4) {
                    failureDetail.set(value);
                }
            }
            if (text.contains("dev_only_exec_attempt") && text.contains("finished_at")) {
                if (index == 2) {
                    attemptOutcome.set(value);
                }
                if (index == 5) {
                    pipelineOutcome.set(value);
                }
            }
        }

        private ResultSet query(String text) {
            if (text.contains("FOR UPDATE")) {
                return locks.incrementAndGet() == 1 ? bytesOnce(taskId.toBytes()) : emptyRows();
            }
            if (text.contains("payload_bytes")) {
                return payloadRow();
            }
            if (text.contains("raw_payload_ref")) {
                return bytesOnce(payloadRef.toBytes());
            }
            return emptyRows();
        }

        private ResultSet payloadRow() {
            AtomicInteger seen = new AtomicInteger();
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "next" -> seen.getAndIncrement() == 0;
                            case "getBytes" -> ((Integer) args[0]) == 3 ? sha256 : payload;
                            case "getLong" -> (long) payload.length;
                            case "wasNull" -> false;
                            case "close" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        private static ResultSet bytesOnce(byte[] value) {
            AtomicInteger seen = new AtomicInteger();
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "next" -> seen.getAndIncrement() == 0;
                            case "getBytes" -> value;
                            case "close" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        private static ResultSet emptyRows() {
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return objectCall(proxy, method.getName(), args);
                        }
                        return switch (method.getName()) {
                            case "next" -> false;
                            case "close" -> null;
                            default -> throw new UnsupportedOperationException(method.getName());
                        };
                    });
        }

        private static Object objectCall(Object proxy, String name, Object[] args) {
            return switch (name) {
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "task-script";
                default -> throw new UnsupportedOperationException(name);
            };
        }
    }
}
