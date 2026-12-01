package com.mtx.rdp.worker.exec;

import com.mtx.rdp.writer.exec.DevOnlyRunningRead;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * 把已有的一次执行放进应用生命周期。
 * <pre>
 * 1. 只调用不带请求键的 DevOnlyExecEntry.runOnce，不复制领取和完成。
 * 2. 停机后不再领取。已经进入本次执行的任务仍由 DevOnlyExecWorker 按本次结果完成。
 * 3. 未知提交、领取失败、完成失败和未预期异常都停止后续领取，不重试，也不另开连接。
 * 4. 一条任务已经提交为失败时，可以继续领取另一条。不恢复 RUNNING，也不重放 Pipeline。
 * 5. 同一条 JDBC 连接只由一个线程调用。
 * 6. 领取前先只读扫描遗留 RUNNING。扫描失败则不领取。扫描不改任务，也不调用 Pipeline。
 * 7. Pipeline 没有独立执行超时。JDBC 超时不能结束一次停在 Pipeline 里的执行。
 * </pre>
 */
public final class WorkerTaskExecution implements SmartLifecycle {

    static final String SOURCE_NAME = "dev-only-exec-worker";

    static final String THREAD_NAME = "mtx-rdp-dev-only-exec";

    private static final Duration THREAD_EXIT_WAIT = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(WorkerTaskExecution.class);

    private final DevOnlyExecWorker worker;

    private final Duration idleInterval;

    private final String placement;

    private final String scope;

    private final String host;

    private final int port;

    private final String database;

    private final Runnable connectionRelease;

    private final Object lifecycle = new Object();

    private final Object idle = new Object();

    private final AtomicBoolean stopRequested = new AtomicBoolean();

    private final AtomicBoolean released = new AtomicBoolean();

    private final CountDownLatch finished = new CountDownLatch(1);

    private ExecutorService executor;

    private boolean started;

    private volatile boolean running;

    WorkerTaskExecution(
            DevOnlyExecWorker worker,
            WorkerTaskExecutionProperties properties,
            Runnable connectionRelease) {
        if (worker == null || properties == null || connectionRelease == null) {
            throw new IllegalArgumentException("执行生命周期依赖不能为空");
        }
        if (properties.getIdleInterval() == null
                || properties.getIdleInterval().isZero()
                || properties.getIdleInterval().isNegative()) {
            throw new IllegalArgumentException("空闲等待必须大于 0");
        }
        this.worker = worker;
        this.idleInterval = properties.getIdleInterval();
        this.placement = properties.getPlacement();
        this.scope = properties.getScope();
        this.host = properties.getHost();
        this.port = properties.getPort();
        this.database = properties.getDatabase();
        this.connectionRelease = connectionRelease;
    }

    public String workerId() {
        return worker.workerId().text();
    }

    boolean stopRequested() {
        return stopRequested.get();
    }

    @Override
    public void start() {
        boolean launched = false;
        synchronized (lifecycle) {
            if (started) {
                return;
            }
            started = true;
            if (stopRequested.get()) {
                finished.countDown();
                return;
            }
            executor = Executors.newSingleThreadExecutor(this::namedThread);
            running = true;
            executor.submit(this::loop);
            launched = true;
        }
        if (launched) {
            log.info(
                    "DEV_ONLY 任务执行已启动 placement={} scope={} host={} port={} database={}",
                    placement,
                    scope,
                    host,
                    port,
                    database);
        }
    }

    @Override
    public void stop() {
        ExecutorService current;
        synchronized (lifecycle) {
            stopRequested.set(true);
            worker.stop();
            synchronized (idle) {
                idle.notifyAll();
            }
            current = executor;
            if (!started) {
                started = true;
                finished.countDown();
            }
        }
        if (current != null) {
            awaitFinished();
            current.shutdown();
            try {
                if (!current.awaitTermination(THREAD_EXIT_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                    throw new IllegalStateException("执行线程没有退出");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待执行线程退出时被中断", exception);
            } finally {
                running = false;
                releaseConnection();
            }
            return;
        }
        running = false;
        releaseConnection();
    }

    public void close() {
        stop();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    private void loop() {
        try {
            if (!stopRequested.get() && !reportRunning()) {
                return;
            }
            while (!stopRequested.get()) {
                DevOnlyExecRunResult result;
                try {
                    result = DevOnlyExecEntry.runOnce(
                            true, placement, scope, host, port, database, worker);
                } catch (RuntimeException exception) {
                    log.error("DEV_ONLY 执行出现未设计的异常，停止领取，不重试", exception);
                    break;
                }
                if (!result.anotherClaimPermitted()) {
                    log.info("DEV_ONLY 执行停止领取 kind={} detail={}", result.kind(), result.detail());
                    break;
                }
                if (stopRequested.get()) {
                    break;
                }
                if (result.kind() == DevOnlyExecRunResult.Kind.IDLE && !pause()) {
                    break;
                }
            }
        } finally {
            running = false;
            finished.countDown();
        }
    }

    private boolean reportRunning() {
        DevOnlyRunningRead read;
        try {
            read = DevOnlyExecEntry.readRunning(true, placement, scope, host, port, database, worker);
        } catch (RuntimeException exception) {
            log.error("DEV_ONLY 启动检查失败，停止领取，不重试", exception);
            return false;
        }
        if (!(read instanceof DevOnlyRunningRead.Found found)) {
            log.error("DEV_ONLY 启动检查失败，停止领取 detail={}", read instanceof DevOnlyRunningRead.Unavailable unavailable
                    ? unavailable.detail()
                    : "扫描结果无效");
            return false;
        }
        if (found.tasks().isEmpty()) {
            log.info("DEV_ONLY 启动扫描遗留 RUNNING 数量=0");
            return true;
        }
        log.info("DEV_ONLY 启动扫描遗留 RUNNING 数量={}", found.tasks().size());
        for (DevOnlyRunningRead.Task task : found.tasks()) {
            log.info(
                    "DEV_ONLY 遗留 RUNNING taskId={} workerId={} startedAt={} attemptId={} "
                            + "attemptWorkerId={} attemptStartedAt={}",
                    task.taskId().text(),
                    task.workerId(),
                    task.startedAt(),
                    task.attemptId() == null ? "无" : task.attemptId().text(),
                    task.attemptWorkerId() == null ? "无" : task.attemptWorkerId(),
                    task.attemptStartedAt() == null ? "无" : task.attemptStartedAt());
        }
        return true;
    }

    private boolean pause() {
        long deadline = System.nanoTime() + idleInterval.toNanos();
        synchronized (idle) {
            while (!stopRequested.get()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return true;
                }
                try {
                    idle.wait(TimeUnit.NANOSECONDS.toMillis(remaining) + 1L);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    private void awaitFinished() {
        boolean interrupted = false;
        while (finished.getCount() > 0) {
            try {
                finished.await();
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void releaseConnection() {
        if (!released.compareAndSet(false, true)) {
            return;
        }
        connectionRelease.run();
    }

    private Thread namedThread(Runnable runnable) {
        Thread thread = new Thread(runnable, THREAD_NAME);
        thread.setDaemon(false);
        return thread;
    }
}
