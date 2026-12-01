package com.mtx.rdp.worker.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrity;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrityReader;
import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.worker.exec.WorkerTaskExecutionConfiguration.ConnectionOpener;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.exec.DevOnlyRunningRead;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLTimeoutException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

class WorkerTaskExecutionTest {

    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    private static final byte[] BODY = new byte[] {1, 2, 3, 4};

    private static final String PASSWORD = "not-the-real-password";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(WorkerTaskExecutionConfiguration.class);

    @Test
    void disabledExecutionDoesNotOpenConnection() {
        AtomicInteger opens = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return DevOnlyJdbcConnectionDouble.open("jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only");
                })
                .withPropertyValues("mtx.rdp.exec.enabled=false")
                .run(context -> assertFalse(context.containsBean("workerTaskExecution")));
        assertEquals(0, opens.get());
        assertFalse(executionThreadAlive());
    }

    @Test
    void acceptanceSwitchDoesNotEnableExecution() {
        AtomicInteger opens = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return DevOnlyJdbcConnectionDouble.open("jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only");
                })
                .withPropertyValues(
                        "MTX_RDP_DEV_EXEC_ACCEPTANCE=true",
                        "mtx.rdp.dev.exec.acceptance=true")
                .run(context -> assertFalse(context.containsBean("workerTaskExecution")));
        assertEquals(0, opens.get());
        assertEquals(0, DevOnlyExecAcceptanceMain.class.getAnnotations().length);
        assertEquals(0, DevOnlyExecAcceptance.class.getAnnotations().length);
        assertNotEquals(DevOnlyExecAcceptance.SOURCE_NAME, WorkerTaskExecution.SOURCE_NAME);
    }

    @Test
    void incompleteTargetFailsBeforeConnection() {
        AtomicInteger opens = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return null;
                })
                .withPropertyValues(enabledProperties("mtx.rdp.exec.host=192.168.1.50"))
                .run(context -> assertTrue(failureText(context.getStartupFailure()).contains("主机不是本机回环地址")));
        assertEquals(0, opens.get());
        assertFalse(executionThreadAlive());
    }

    @Test
    void missingExternalDigestDoesNotBlockClaim() {
        AtomicInteger opens = new AtomicInteger();
        List<String> statements = new CopyOnWriteArrayList<>();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return idleConnection(statements);
                })
                .withPropertyValues(enabledProperties())
                .run(context -> {
                    assertTrue(context.containsBean("workerTaskExecution"));
                    awaitTrue(() -> statements.stream().anyMatch(sql -> sql.contains("FOR UPDATE SKIP LOCKED")));
                });
        assertEquals(1, opens.get());
        assertEquals(2, statements.size());
        assertTrue(statements.get(0).contains("status = 'RUNNING'"));
        assertFalse(statements.get(0).contains("FOR UPDATE"));
        assertTrue(statements.stream().noneMatch(sql -> sql.contains("dev_only_raw_payload_probe")));
        assertTrue(statements.stream().noneMatch(sql -> sql.contains("payload_sha256")));
    }

    @Test
    void rejectedConnectionClosesAndDoesNotStartThread() {
        AtomicInteger opens = new AtomicInteger();
        AtomicInteger closes = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return countingConnection(closes, "other", "jdbc:mysql://127.0.0.1:3306/other");
                })
                .withPropertyValues(enabledProperties())
                .run(context -> {
                    String failure = failureText(context.getStartupFailure());
                    assertTrue(failure.contains("数据库不是 mtx_rdp_dev_only"));
                    assertFalse(failure.contains(PASSWORD));
                });
        assertEquals(1, opens.get());
        assertEquals(1, closes.get());
        assertFalse(executionThreadAlive());
    }

    @Test
    void enabledExecutionAssemblesExistingClaim() {
        AtomicInteger opens = new AtomicInteger();
        List<String> statements = new CopyOnWriteArrayList<>();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return idleConnection(statements);
                })
                .withPropertyValues(enabledProperties())
                .run(context -> {
                    WorkerTaskExecution execution = context.getBean(WorkerTaskExecution.class);
                    assertFalse(execution.workerId().isBlank());
                    awaitTrue(() -> statements.stream().anyMatch(sql -> sql.contains("FOR UPDATE SKIP LOCKED")
                            && !sql.contains("request_key")));
                });
        assertEquals(1, opens.get());
        assertEquals(2, statements.size());
        assertTrue(statements.get(0).contains("status = 'RUNNING'"));
        assertFalse(statements.get(0).contains("FOR UPDATE"));
        assertTrue(statements.get(1).contains("FOR UPDATE SKIP LOCKED"));
        assertFalse(statements.get(1).contains("request_key"));
        assertFalse(executionThreadAlive());
    }

    @Test
    void passwordStaysOutOfText() {
        WorkerTaskExecutionProperties properties = properties();
        assertFalse(properties.toString().contains(PASSWORD));
        assertEquals("连接失败", WorkerTaskExecutionConfiguration.redact("连接失败", PASSWORD));
        assertEquals("连接失败: ***", WorkerTaskExecutionConfiguration.redact("连接失败: " + PASSWORD, PASSWORD));
        properties.requireReady();
    }

    @Test
    void shutdownDuringIdleDoesNotClaimAgain() {
        AtomicInteger claims = new AtomicInteger();
        Harness harness = harness(PipelineOutcome.SUCCEEDED);
        when(harness.tasks.claim(anyString(), any())).thenAnswer(invocation -> {
            claims.incrementAndGet();
            return new ExecClaimResult.None(true);
        });
        WorkerTaskExecution execution = execution(harness, new AtomicInteger());
        try {
            execution.start();
            awaitTrue(() -> claims.get() == 1);
            execution.close();
            assertEquals(1, claims.get());
            verify(harness.tasks, never()).claim(anyString(), any(), anyString());
            assertFalse(executionThreadAlive());
        } finally {
            execution.close();
        }
    }

    @Test
    void inFlightTaskStillCompletesAndDoesNotClaimAgain() throws Exception {
        Harness harness = harness(PipelineOutcome.SUCCEEDED);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(harness.payloads.readIntegrity(any())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("测试没有放开正在执行的任务");
            }
            return matching(BODY);
        });
        when(harness.tasks.claim(anyString(), any()))
                .thenAnswer(invocation -> claimed(invocation.getArgument(0)));
        WorkerTaskExecution execution = execution(harness, new AtomicInteger());
        AtomicReference<Throwable> stopFailure = new AtomicReference<>();
        Thread stopper = new Thread(() -> {
            try {
                execution.close();
            } catch (RuntimeException exception) {
                stopFailure.set(exception);
            }
        }, "stop-test");
        try {
            execution.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            stopper.start();
            awaitTrue(execution::stopRequested);
            release.countDown();
            stopper.join(5_000L);
            assertFalse(stopper.isAlive());
            assertNull(stopFailure.get());
            verify(harness.tasks, times(1)).claim(anyString(), any());
            verify(harness.tasks, times(1)).complete(any());
            verify(harness.tasks, never()).claim(anyString(), any(), anyString());
        } finally {
            release.countDown();
            execution.close();
        }
    }

    @Test
    void singleTaskFailureDoesNotStopTheLifecycle() {
        AtomicInteger claims = new AtomicInteger();
        AtomicInteger pipelineCalls = new AtomicInteger();
        Harness harness = harness(PipelineOutcome.WRITER_FAILED, pipelineCalls);
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));
        when(harness.tasks.claim(anyString(), any())).thenAnswer(invocation -> {
            int count = claims.incrementAndGet();
            if (count == 1) {
                return claimed(invocation.getArgument(0));
            }
            return new ExecClaimResult.None(true);
        });
        WorkerTaskExecution execution = execution(harness, new AtomicInteger());
        try {
            execution.start();
            awaitTrue(() -> claims.get() == 2);
            execution.close();
            assertEquals(2, claims.get());
            assertEquals(1, pipelineCalls.get());
            verify(harness.tasks, times(1)).complete(any());
            assertFalse(execution.isRunning());
        } finally {
            execution.close();
        }
    }

    @Test
    void databaseExceptionDoesNotClaimAgain() {
        Harness harness = harness(PipelineOutcome.SUCCEEDED);
        when(harness.tasks.claim(anyString(), any())).thenThrow(new IllegalStateException("数据库连接异常"));
        WorkerTaskExecution execution = execution(harness, new AtomicInteger());
        try {
            execution.start();
            awaitTrue(() -> !execution.isRunning());
            execution.close();
            verify(harness.tasks, times(1)).claim(anyString(), any());
            verify(harness.tasks, never()).complete(any());
            verify(harness.payloads, never()).readIntegrity(any());
        } finally {
            execution.close();
        }
    }

    @Test
    void commitUnknownDoesNotRetry() {
        Harness harness = harness(PipelineOutcome.SUCCEEDED);
        when(harness.tasks.claim(anyString(), any()))
                .thenReturn(new ExecClaimResult.CommitUnknown("领取提交结果未知", false));
        AtomicInteger releases = new AtomicInteger();
        WorkerTaskExecution execution = execution(harness, releases);
        try {
            execution.start();
            awaitTrue(() -> !execution.isRunning());
            execution.close();
            verify(harness.tasks, times(1)).readRunning();
            verify(harness.tasks, times(1)).claim(anyString(), any());
            verify(harness.tasks).discardConnection();
            verify(harness.tasks, never()).complete(any());
            verify(harness.payloads, never()).readIntegrity(any());
            assertEquals(1, releases.get());
        } finally {
            execution.close();
        }
    }

    @Test
    void reusableClaimFailureDoesNotRetry() {
        Harness harness = harness(PipelineOutcome.SUCCEEDED);
        when(harness.tasks.claim(anyString(), any())).thenReturn(
                new ExecClaimResult.DefiniteFailure("连接已有未提交事务，本次领取不接管", true));
        WorkerTaskExecution execution = execution(harness, new AtomicInteger());
        try {
            execution.start();
            awaitTrue(() -> !execution.isRunning());
            execution.close();
            verify(harness.tasks, times(1)).claim(anyString(), any());
            verify(harness.tasks, never()).complete(any());
        } finally {
            execution.close();
        }
    }

    @Test
    void illegalStatementTimeoutFailsBeforeConnection() {
        AtomicInteger opens = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> {
                    opens.incrementAndGet();
                    return idleConnection(new CopyOnWriteArrayList<>());
                })
                .withPropertyValues(enabledProperties("mtx.rdp.exec.statement-timeout=0s"))
                .run(context -> assertTrue(failureText(context.getStartupFailure()).contains("语句超时必须为正数")));
        assertEquals(0, opens.get());
    }

    @Test
    void fractionalStatementTimeoutIsRejected() {
        WorkerTaskExecutionProperties properties = properties();
        properties.setStatementTimeout(Duration.ofMillis(500));
        IllegalStateException failure = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class, properties::requireReady);
        assertTrue(failure.getMessage().contains("整数秒"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void startupScanLogsEmptyRunning(CapturedOutput output) {
        List<String> statements = new CopyOnWriteArrayList<>();
        runner.withBean(ConnectionOpener.class, () -> properties -> idleConnection(statements))
                .withPropertyValues(enabledProperties())
                .run(context -> awaitTrue(() -> statements.stream().anyMatch(sql -> sql.contains("FOR UPDATE"))));
        assertTrue(output.getOut().contains("DEV_ONLY 启动扫描遗留 RUNNING 数量=0"));
        assertTrue(statements.stream().noneMatch(sql -> sql.contains("SET status") || sql.contains("INSERT INTO")));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void startupScanReportsRunningWithoutChangingRows(CapturedOutput output) {
        RawPayloadRef taskId = RawPayloadRef.generate();
        List<String> statements = new CopyOnWriteArrayList<>();
        AtomicInteger updates = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> runningConnection(statements, updates, taskId))
                .withPropertyValues(enabledProperties())
                .run(context -> awaitTrue(() -> statements.stream().anyMatch(sql -> sql.contains("FOR UPDATE"))));
        assertEquals(0, updates.get());
        assertTrue(statements.stream().anyMatch(sql -> sql.contains("status = 'RUNNING'") && !sql.contains("FOR UPDATE")));
        assertTrue(statements.stream().noneMatch(sql -> sql.contains("SET status")));
        assertTrue(output.getOut().contains("DEV_ONLY 启动扫描遗留 RUNNING 数量=1"));
        assertTrue(output.getOut().contains(taskId.text()));
        assertTrue(output.getOut().contains("old-worker"));
        assertTrue(output.getOut().contains("attemptId="));
    }

    @Test
    void scanFailureDoesNotClaim() {
        List<String> statements = new CopyOnWriteArrayList<>();
        AtomicInteger closes = new AtomicInteger();
        runner.withBean(ConnectionOpener.class, () -> properties -> failingScanConnection(statements, closes))
                .withPropertyValues(enabledProperties())
                .run(context -> {
                    WorkerTaskExecution execution = context.getBean(WorkerTaskExecution.class);
                    awaitTrue(() -> !execution.isRunning());
                });
        assertTrue(statements.stream().anyMatch(sql -> sql.contains("status = 'RUNNING'")));
        assertTrue(statements.stream().noneMatch(sql -> sql.contains("FOR UPDATE")));
        assertEquals(1, closes.get());
        assertFalse(executionThreadAlive());
    }

    @Test
    void shutdownWaitsForStatementTimeoutOnTheWorkerThread() throws Exception {
        List<String> statements = new CopyOnWriteArrayList<>();
        AtomicInteger closes = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        runner.withBean(ConnectionOpener.class, () -> properties -> blockingLockConnection(
                        statements, closes, entered, release, interrupted))
                .withPropertyValues(enabledProperties())
                .run(context -> {
                    WorkerTaskExecution execution = context.getBean(WorkerTaskExecution.class);
                    assertTrue(entered.await(5, TimeUnit.SECONDS));
                    AtomicReference<Throwable> stopFailure = new AtomicReference<>();
                    Thread stopper = new Thread(() -> {
                        try {
                            execution.close();
                        } catch (RuntimeException exception) {
                            stopFailure.set(exception);
                        }
                    }, "stop-test");
                    stopper.start();
                    awaitTrue(execution::stopRequested);
                    Thread.sleep(100L);
                    assertEquals(0, closes.get());
                    assertTrue(stopper.isAlive());
                    release.countDown();
                    stopper.join(5_000L);
                    assertFalse(stopper.isAlive());
                    assertNull(stopFailure.get());
                    assertFalse(interrupted.get());
                    assertEquals(1, closes.get());
                });
        assertFalse(executionThreadAlive());
    }

    @Test
    void pipelineHasNoSeparateTimeoutAndShutdownDoesNotCloseConnection() throws Exception {
        assertTrue(java.util.Arrays.stream(WorkerTaskExecutionProperties.class.getMethods())
                .map(method -> method.getName().toLowerCase())
                .noneMatch(name -> name.contains("pipeline") && name.contains("timeout")));
        Harness harness = harness(PipelineOutcome.SUCCEEDED);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicInteger pipelineCalls = new AtomicInteger();
        harness.worker = new DevOnlyExecWorker(
                harness.tasks,
                harness.payloads,
                pipelineBlocking(entered, release, interrupted, pipelineCalls),
                WorkerTaskExecution.SOURCE_NAME,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(harness.payloads.readIntegrity(any())).thenReturn(matching(BODY));
        when(harness.tasks.claim(anyString(), any()))
                .thenAnswer(invocation -> claimed(invocation.getArgument(0)));
        AtomicInteger releases = new AtomicInteger();
        WorkerTaskExecution execution = execution(harness, releases);
        AtomicReference<Throwable> stopFailure = new AtomicReference<>();
        Thread stopper = new Thread(() -> {
            try {
                execution.close();
            } catch (RuntimeException exception) {
                stopFailure.set(exception);
            }
        }, "stop-test");
        try {
            execution.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            stopper.start();
            awaitTrue(execution::stopRequested);
            Thread.sleep(100L);
            assertEquals(0, releases.get());
            assertTrue(stopper.isAlive());
            release.countDown();
            stopper.join(5_000L);
            assertFalse(stopper.isAlive());
            assertNull(stopFailure.get());
            assertFalse(interrupted.get());
            assertEquals(1, pipelineCalls.get());
            verify(harness.tasks, times(1)).complete(any());
        } finally {
            release.countDown();
            execution.close();
        }
    }

    private static WorkerTaskExecution execution(Harness harness, AtomicInteger releases) {
        return new WorkerTaskExecution(harness.worker, properties(), releases::incrementAndGet);
    }

    private static WorkerTaskExecutionProperties properties() {
        WorkerTaskExecutionProperties properties = new WorkerTaskExecutionProperties();
        properties.setEnabled(true);
        properties.setHost("127.0.0.1");
        properties.setUser("mtx_rdp_dev");
        properties.setPassword(PASSWORD);
        properties.setIdleInterval(Duration.ofHours(1));
        return properties;
    }

    private static String[] enabledProperties(String... overrides) {
        String[] values = new String[9 + overrides.length];
        values[0] = "mtx.rdp.exec.enabled=true";
        values[1] = "mtx.rdp.exec.placement=LOCAL";
        values[2] = "mtx.rdp.exec.scope=DEV_ONLY";
        values[3] = "mtx.rdp.exec.host=127.0.0.1";
        values[4] = "mtx.rdp.exec.port=3306";
        values[5] = "mtx.rdp.exec.database=mtx_rdp_dev_only";
        values[6] = "mtx.rdp.exec.user=mtx_rdp_dev";
        values[7] = "mtx.rdp.exec.password=" + PASSWORD;
        values[8] = "mtx.rdp.exec.idle-interval=1h";
        System.arraycopy(overrides, 0, values, 9, overrides.length);
        return values;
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

    private static void awaitTrue(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("条件没有在时限内成立");
            }
            Thread.onSpinWait();
        }
    }

    private static boolean executionThreadAlive() {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (WorkerTaskExecution.THREAD_NAME.equals(thread.getName()) && thread.isAlive()) {
                return true;
            }
        }
        return false;
    }

    private static DevOnlyRawPayloadIntegrity matching(byte[] body) {
        return DevOnlyRawPayloadIntegrity.present(body, (long) body.length, PayloadSha256.digest(body));
    }

    private static ExecClaimResult.Claimed claimed(String workerId) {
        return new ExecClaimResult.Claimed(
                RawPayloadRef.generate(), RawPayloadRef.generate(), RawPayloadRef.generate(), workerId, true);
    }

    private static Harness harness(PipelineOutcome outcome) {
        return harness(outcome, new AtomicInteger());
    }

    private static Harness harness(PipelineOutcome outcome, AtomicInteger pipelineCalls) {
        DevOnlyExecTaskStore tasks = org.mockito.Mockito.mock(DevOnlyExecTaskStore.class);
        DevOnlyRawPayloadIntegrityReader payloads = org.mockito.Mockito.mock(DevOnlyRawPayloadIntegrityReader.class);
        when(tasks.readRunning()).thenReturn(new DevOnlyRunningRead.Found(List.of(), true));
        when(tasks.complete(any())).thenReturn(new ExecCompleteResult.Completed(true));
        when(tasks.executionConnection()).thenReturn(DevOnlyJdbcConnectionDouble.open(
                "jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only"));
        Harness harness = new Harness(tasks, payloads);
        harness.worker = new DevOnlyExecWorker(
                tasks,
                payloads,
                pipeline(outcome, pipelineCalls),
                WorkerTaskExecution.SOURCE_NAME,
                Clock.fixed(NOW, ZoneOffset.UTC));
        return harness;
    }

    private static SinglePassPipeline pipeline(PipelineOutcome outcome, AtomicInteger calls) {
        return new SinglePassPipeline(
                (context, input) -> {
                    calls.incrementAndGet();
                    return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
                },
                (context, ingested) -> TransformResult.accepted(
                        new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), "text")),
                (context, transformed) -> QualityResult.passed(transformed),
                (context, accepted) -> outcome == PipelineOutcome.WRITER_FAILED
                        ? WriteResult.failed("写入失败")
                        : WriteResult.accepted("memory"));
    }

    private static SinglePassPipeline pipelineBlocking(
            CountDownLatch entered, CountDownLatch release, AtomicBoolean interrupted, AtomicInteger calls) {
        return new SinglePassPipeline(
                (context, input) -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("测试没有放开 Pipeline");
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Pipeline 等待被中断", exception);
                    }
                    interrupted.set(Thread.currentThread().isInterrupted());
                    return ConnectorResult.accepted(new IngestedPayload(input.rawPayload(), input.sourceName()));
                },
                (context, ingested) -> TransformResult.accepted(
                        new TransformedPayload(ingested.rawPayload(), ingested.sourceName(), "text")),
                (context, transformed) -> QualityResult.passed(transformed),
                (context, accepted) -> WriteResult.accepted("memory"));
    }

    private static Connection runningConnection(List<String> statements, AtomicInteger updates, RawPayloadRef taskId) {
        RawPayloadRef attemptId = RawPayloadRef.generate();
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
                        case "prepareStatement" -> runningStatement(
                                statements, updates, (String) args[0], taskId, attemptId);
                        case "commit", "rollback" -> null;
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static PreparedStatement runningStatement(
            List<String> statements, AtomicInteger updates, String sql, RawPayloadRef taskId, RawPayloadRef attemptId) {
        statements.add(sql);
        boolean running = sql.contains("status = 'RUNNING'");
        AtomicBoolean consumed = new AtomicBoolean();
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectCall(proxy, method.getName(), args);
                    }
                    return switch (method.getName()) {
                        case "setQueryTimeout", "setBytes", "setString", "setTimestamp", "close" -> null;
                        case "executeUpdate" -> {
                            updates.incrementAndGet();
                            throw new SQLTimeoutException("scan must not update");
                        }
                        case "executeQuery" -> running ? runningRows(consumed, taskId, attemptId) : emptyRows();
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static ResultSet runningRows(AtomicBoolean consumed, RawPayloadRef taskId, RawPayloadRef attemptId) {
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectCall(proxy, method.getName(), args);
                    }
                    return switch (method.getName()) {
                        case "next" -> consumed.compareAndSet(false, true);
                        case "getBytes" -> ((Integer) args[0]) == 1 ? taskId.toBytes() : attemptId.toBytes();
                        case "getString" -> "old-worker";
                        case "getTimestamp" -> Timestamp.from(NOW);
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static Connection failingScanConnection(List<String> statements, AtomicInteger closes) {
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
                        case "prepareStatement" -> failingStatement(statements, (String) args[0]);
                        case "commit", "rollback" -> null;
                        case "close" -> {
                            closes.incrementAndGet();
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static PreparedStatement failingStatement(List<String> statements, String sql) {
        statements.add(sql);
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectCall(proxy, method.getName(), args);
                    }
                    return switch (method.getName()) {
                        case "setQueryTimeout", "close" -> null;
                        case "executeQuery" -> {
                            throw new SQLTimeoutException("scan timed out");
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static Connection blockingLockConnection(
            List<String> statements,
            AtomicInteger closes,
            CountDownLatch entered,
            CountDownLatch release,
            AtomicBoolean interrupted) {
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
                        case "prepareStatement" -> blockingStatement(statements, (String) args[0], entered, release, interrupted);
                        case "commit", "rollback" -> null;
                        case "close" -> {
                            closes.incrementAndGet();
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static PreparedStatement blockingStatement(
            List<String> statements,
            String sql,
            CountDownLatch entered,
            CountDownLatch release,
            AtomicBoolean interrupted) {
        statements.add(sql);
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectCall(proxy, method.getName(), args);
                    }
                    return switch (method.getName()) {
                        case "setQueryTimeout", "close" -> null;
                        case "executeQuery" -> {
                            if (sql.contains("FOR UPDATE")) {
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("测试没有放开阻塞语句");
                                }
                                interrupted.set(Thread.currentThread().isInterrupted());
                                throw new SQLTimeoutException("statement timed out");
                            }
                            yield emptyRows();
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static Connection idleConnection(List<String> statements) {
        AtomicBoolean autoCommit = new AtomicBoolean(true);
        return connection(autoCommit, statements, "mtx_rdp_dev_only", "jdbc:mysql://127.0.0.1:3306/mtx_rdp_dev_only",
                new AtomicInteger());
    }

    private static Connection countingConnection(AtomicInteger closes, String catalog, String url) {
        return connection(new AtomicBoolean(true), new ArrayList<>(), catalog, url, closes);
    }

    private static Connection connection(
            AtomicBoolean autoCommit, List<String> statements, String catalog, String url, AtomicInteger closes) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectCall(proxy, method.getName(), args);
                    }
                    return switch (method.getName()) {
                        case "isClosed" -> false;
                        case "getCatalog" -> catalog;
                        case "getMetaData" -> DevOnlyJdbcConnectionDouble.open(url).getMetaData();
                        case "getAutoCommit" -> autoCommit.get();
                        case "setAutoCommit" -> {
                            autoCommit.set((Boolean) args[0]);
                            yield null;
                        }
                        case "prepareStatement" -> statement(statements, (String) args[0]);
                        case "commit", "rollback" -> null;
                        case "close" -> {
                            closes.incrementAndGet();
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static PreparedStatement statement(List<String> statements, String sql) {
        statements.add(sql);
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectCall(proxy, method.getName(), args);
                    }
                    return switch (method.getName()) {
                        case "setQueryTimeout" -> null;
                        case "executeQuery" -> emptyRows();
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
    }

    private static ResultSet emptyRows() {
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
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
            case "toString" -> proxy.getClass().getName();
            default -> throw new UnsupportedOperationException(name);
        };
    }

    private static final class Harness {
        private final DevOnlyExecTaskStore tasks;
        private final DevOnlyRawPayloadIntegrityReader payloads;
        private DevOnlyExecWorker worker;

        private Harness(DevOnlyExecTaskStore tasks, DevOnlyRawPayloadIntegrityReader payloads) {
            this.tasks = tasks;
            this.payloads = payloads;
        }
    }
}
