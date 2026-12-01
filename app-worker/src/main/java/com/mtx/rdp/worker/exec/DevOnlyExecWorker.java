package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCompletion;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.exec.DevOnlyRunningRead;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrity;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrityReader;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;

/**
 * 一次 DEV_ONLY 领取和执行。
 * <pre>
 * 1. runOnce 只接受 DevOnlyExecEntry 发出、并绑定本执行连接的许可。没有许可或连接不一致不能领取。
 *    带请求键的 runAccepted 只锁定该键，不扫描其他 PENDING 任务。
 * 2. 领取提交结果未知时不读原文，不调用 Pipeline，也不写成失败。
 * 3. 原文完整性只使用一次读取结果。行不存在或正文无法读取记 PAYLOAD_READ。
 *    预期缺失、长度超范围、长度或摘要不一致都不调用 Pipeline，并记 PAYLOAD_DIGEST。
 *    预期摘要来自这一行的 payload_sha256，不用本次算出的摘要代替，也不读 Attempt 观察列。
 * 4. 完成提交结果未知时不再次完成，也不重放 Pipeline。
 * 5. 停机后不再领取。已经进入本次执行的任务仍按本次结果完成。
 * </pre>
 */
public final class DevOnlyExecWorker {

    static final String PAYLOAD_READ = "PAYLOAD_READ";

    static final String PAYLOAD_DIGEST = "PAYLOAD_DIGEST";

    private static final String DETAIL_READ_FAILED = "按引用读取失败";

    private static final String DETAIL_ABSENT = "原文不存在";

    private static final String DETAIL_UNREADABLE = "正文无法读取";

    private static final String DETAIL_LENGTH_MISSING = "预期长度缺失";

    private static final String DETAIL_SHA_MISSING = "预期摘要缺失";

    private static final String DETAIL_LENGTH_RANGE = "预期长度超出可读取范围";

    private static final String DETAIL_LENGTH_MISMATCH = "读回长度不一致";

    private static final String DETAIL_SHA_MISMATCH = "读回摘要不一致";

    private static final String DETAIL_SHA_COMPUTE = "摘要校验失败";

    private static final long MAX_PAYLOAD_LENGTH = Integer.MAX_VALUE;

    private final DevOnlyExecTaskStore tasks;

    private final DevOnlyRawPayloadIntegrityReader payloads;

    private final SinglePassPipeline pipeline;

    private final DevOnlyExecWorkerId workerId;

    private final String sourceName;

    private final Clock clock;

    private volatile boolean stopped;

    public DevOnlyExecWorker(
            DevOnlyExecTaskStore tasks,
            DevOnlyRawPayloadIntegrityReader payloads,
            SinglePassPipeline pipeline,
            String sourceName,
            Clock clock) {
        if (tasks == null || payloads == null || pipeline == null || clock == null) {
            throw new IllegalArgumentException("执行依赖不能为空");
        }
        if (sourceName == null || sourceName.isBlank()) {
            throw new IllegalArgumentException("来源名称不能为空");
        }
        this.tasks = tasks;
        this.payloads = payloads;
        this.pipeline = pipeline;
        this.workerId = DevOnlyExecWorkerId.generate();
        this.sourceName = sourceName;
        this.clock = clock;
    }

    public DevOnlyExecWorkerId workerId() {
        return workerId;
    }

    public void stop() {
        stopped = true;
    }

    Connection executionConnection() {
        return tasks.executionConnection();
    }

    DevOnlyExecRunResult runOnce(DevOnlyExecEntry.Permit permit) {
        return claimAndExecute(permit, null);
    }

    /**
     * 启动扫描只读取遗留 RUNNING。不领取，不完成，也不调用 Pipeline。
     */
    DevOnlyRunningRead readRunning(DevOnlyExecEntry.Permit permit) {
        if (permit == null) {
            throw new IllegalArgumentException("缺少已通过的启动许可");
        }
        if (permit.connection() != tasks.executionConnection()) {
            return new DevOnlyRunningRead.Unavailable("校验连接与执行连接不一致", true);
        }
        if (stopped) {
            return new DevOnlyRunningRead.Unavailable("执行者已停机", true);
        }
        DevOnlyRunningRead read = tasks.readRunning();
        if (!(read instanceof DevOnlyRunningRead.Found)) {
            release(read.connectionReusable());
        }
        return read;
    }

    DevOnlyExecRunResult runAccepted(DevOnlyExecEntry.Permit permit, String requestKey) {
        if (requestKey == null || requestKey.isEmpty()) {
            throw new IllegalArgumentException("验收请求键不能为空");
        }
        return claimAndExecute(permit, requestKey);
    }

    private DevOnlyExecRunResult claimAndExecute(DevOnlyExecEntry.Permit permit, String requestKey) {
        if (permit == null) {
            throw new IllegalArgumentException("缺少已通过的启动许可");
        }
        if (permit.connection() != tasks.executionConnection()) {
            return result(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, "校验连接与执行连接不一致", null, false, false);
        }
        if (stopped) {
            return result(DevOnlyExecRunResult.Kind.STOPPED, "执行者已停机", null, false, false);
        }
        ExecClaimResult claimed = requestKey == null
                ? tasks.claim(workerId.text(), clock.instant())
                : tasks.claim(workerId.text(), clock.instant(), requestKey);
        if (claimed instanceof ExecClaimResult.CommitUnknown unknown) {
            release(false);
            return result(DevOnlyExecRunResult.Kind.CLAIM_COMMIT_UNKNOWN, unknown.detail(), null, false, false);
        }
        if (claimed instanceof ExecClaimResult.DefiniteFailure failure) {
            release(failure.connectionReusable());
            return result(DevOnlyExecRunResult.Kind.CLAIM_FAILED, failure.detail(), null, false, false);
        }
        if (claimed instanceof ExecClaimResult.None none) {
            release(none.connectionReusable());
            return result(DevOnlyExecRunResult.Kind.IDLE, "没有领到任务", null, false, none.connectionReusable());
        }
        ExecClaimResult.Claimed accepted = (ExecClaimResult.Claimed) claimed;
        if (!accepted.connectionReusable()) {
            release(false);
            return result(DevOnlyExecRunResult.Kind.CLAIM_FAILED, "领取已提交但连接不可继续复用", null, false, false);
        }
        return execute(accepted);
    }

    private DevOnlyExecRunResult execute(ExecClaimResult.Claimed claimed) {
        IntegrityDecision decision = inspect(claimed.rawPayloadRef());
        if (decision instanceof IntegrityDecision.Failed failed) {
            return finishWithoutPipeline(
                    claimed, failed.category(), failed.detail(), failed.length(), failed.sha256());
        }
        IntegrityDecision.Ready ready = (IntegrityDecision.Ready) decision;
        PipelineExecutionResult pipelineResult = pipeline.execute(new PipelineInput(ready.payload(), sourceName));
        return finishPipeline(claimed, pipelineResult, ready.length(), ready.sha256());
    }

    private IntegrityDecision inspect(RawPayloadRef reference) {
        DevOnlyRawPayloadIntegrity read;
        try {
            read = payloads.readIntegrity(reference);
        } catch (RuntimeException ignored) {
            return IntegrityDecision.failed(PAYLOAD_READ, DETAIL_READ_FAILED, null, null);
        }
        if (read instanceof DevOnlyRawPayloadIntegrity.Unreadable unreadable) {
            String detail = DETAIL_UNREADABLE.equals(unreadable.detail()) ? DETAIL_UNREADABLE : DETAIL_READ_FAILED;
            return IntegrityDecision.failed(PAYLOAD_READ, detail, null, null);
        }
        if (read == null) {
            return IntegrityDecision.failed(PAYLOAD_READ, DETAIL_READ_FAILED, null, null);
        }
        if (read instanceof DevOnlyRawPayloadIntegrity.Absent) {
            return IntegrityDecision.failed(PAYLOAD_READ, DETAIL_ABSENT, null, null);
        }
        if (!(read instanceof DevOnlyRawPayloadIntegrity.Present present)) {
            return IntegrityDecision.failed(PAYLOAD_READ, DETAIL_READ_FAILED, null, null);
        }
        byte[] payload = present.payload();
        int actualLength = payload.length;
        if (present.payloadLength() == null) {
            return IntegrityDecision.failed(PAYLOAD_DIGEST, DETAIL_LENGTH_MISSING, actualLength, null);
        }
        if (present.payloadSha256() == null) {
            return IntegrityDecision.failed(PAYLOAD_DIGEST, DETAIL_SHA_MISSING, actualLength, null);
        }
        long expectedLength = present.payloadLength();
        if (expectedLength < 0 || expectedLength > MAX_PAYLOAD_LENGTH) {
            return IntegrityDecision.failed(PAYLOAD_DIGEST, DETAIL_LENGTH_RANGE, actualLength, null);
        }
        byte[] actualSha256;
        try {
            actualSha256 = PayloadSha256.digest(payload);
        } catch (RuntimeException ignored) {
            return IntegrityDecision.failed(PAYLOAD_DIGEST, DETAIL_SHA_COMPUTE, actualLength, null);
        }
        if (expectedLength != actualLength) {
            return IntegrityDecision.failed(PAYLOAD_DIGEST, DETAIL_LENGTH_MISMATCH, actualLength, actualSha256);
        }
        if (!Arrays.equals(present.payloadSha256(), actualSha256)) {
            return IntegrityDecision.failed(PAYLOAD_DIGEST, DETAIL_SHA_MISMATCH, actualLength, actualSha256);
        }
        return new IntegrityDecision.Ready(payload, actualLength, actualSha256);
    }

    private DevOnlyExecRunResult finishWithoutPipeline(
            ExecClaimResult.Claimed claimed, String category, String detail, Integer length, byte[] sha256) {
        ExecCompleteResult completed = tasks.complete(completion(
                claimed, ExecTaskStatus.FAILED, category, detail, null, length, sha256));
        DevOnlyExecRunResult.Kind kind = PAYLOAD_READ.equals(category)
                ? DevOnlyExecRunResult.Kind.READ_FAILED
                : DevOnlyExecRunResult.Kind.DIGEST_FAILED;
        return afterComplete(completed, null, false, kind);
    }

    private DevOnlyExecRunResult finishPipeline(
            ExecClaimResult.Claimed claimed, PipelineExecutionResult pipelineResult, int length, byte[] sha256) {
        boolean succeeded = pipelineResult.outcome() == PipelineOutcome.SUCCEEDED;
        ExecCompletion completion = succeeded
                ? completion(claimed, ExecTaskStatus.SUCCEEDED, null, null,
                        pipelineResult.outcome().name(), length, sha256)
                : completion(claimed, ExecTaskStatus.FAILED, pipelineResult.outcome().name(),
                        limit(pipelineResult.detail()), pipelineResult.outcome().name(), length, sha256);
        ExecCompleteResult completed = tasks.complete(completion);
        DevOnlyExecRunResult.Kind kind = succeeded
                ? DevOnlyExecRunResult.Kind.PIPELINE_SUCCEEDED
                : DevOnlyExecRunResult.Kind.PIPELINE_FAILED;
        return afterComplete(completed, pipelineResult.outcome(), true, kind);
    }

    private DevOnlyExecRunResult afterComplete(
            ExecCompleteResult completed, PipelineOutcome outcome, boolean invoked, DevOnlyExecRunResult.Kind kind) {
        if (completed instanceof ExecCompleteResult.CommitUnknown unknown) {
            release(false);
            return result(DevOnlyExecRunResult.Kind.COMPLETE_COMMIT_UNKNOWN, unknown.detail(), outcome, invoked, false);
        }
        if (completed instanceof ExecCompleteResult.DefiniteFailure failure) {
            release(failure.connectionReusable());
            return result(kind, failure.detail(), outcome, invoked, false);
        }
        ExecCompleteResult.Completed done = (ExecCompleteResult.Completed) completed;
        release(done.connectionReusable());
        return result(kind, "完成事务已提交", outcome, invoked, done.connectionReusable());
    }

    private ExecCompletion completion(
            ExecClaimResult.Claimed claimed,
            ExecTaskStatus status,
            String category,
            String detail,
            String pipelineOutcome,
            Integer length,
            byte[] sha256) {
        return new ExecCompletion(
                claimed.taskId(),
                claimed.workerId(),
                status,
                category,
                detail,
                pipelineOutcome,
                length,
                sha256,
                Instant.now(clock));
    }

    private void release(boolean reusable) {
        if (!reusable) {
            tasks.discardConnection();
        }
    }

    private static DevOnlyExecRunResult result(
            DevOnlyExecRunResult.Kind kind,
            String detail,
            PipelineOutcome outcome,
            boolean invoked,
            boolean anotherClaimPermitted) {
        return new DevOnlyExecRunResult(kind, detail, outcome, invoked, anotherClaimPermitted);
    }

    private static String limit(String detail) {
        if (detail.codePointCount(0, detail.length()) <= ExecCompletion.FAILURE_DETAIL_MAX_CODE_POINTS) {
            return detail;
        }
        return detail.substring(0, detail.offsetByCodePoints(0, ExecCompletion.FAILURE_DETAIL_MAX_CODE_POINTS));
    }

    private sealed interface IntegrityDecision permits IntegrityDecision.Ready, IntegrityDecision.Failed {

        static IntegrityDecision failed(String category, String detail, Integer length, byte[] sha256) {
            return new Failed(category, detail, length, sha256);
        }

        record Ready(byte[] payload, int length, byte[] sha256) implements IntegrityDecision {
        }

        record Failed(String category, String detail, Integer length, byte[] sha256) implements IntegrityDecision {
        }
    }
}
