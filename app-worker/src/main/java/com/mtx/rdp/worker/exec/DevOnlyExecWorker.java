package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCompletion;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadStore;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;

/**
 * 一次 DEV_ONLY 领取和执行。
 * <pre>
 * 1. runOnce 只接受 DevOnlyExecEntry 发出、并绑定本执行连接的许可。没有许可或连接不一致不能领取。
 *    带请求键的 runAccepted 只锁定该键，不扫描其他 PENDING 任务。
 * 2. 领取提交结果未知时不读原文，不调用 Pipeline，也不写成失败。
 * 3. 读取失败、摘要缺失、摘要异常和摘要不一致都不调用 Pipeline。Pipeline 结果只记录实际返回值。
 * 4. 完成提交结果未知时不再次完成，也不重放 Pipeline。
 * 5. 停机后不再领取。已经进入本次执行的任务仍按本次结果完成。
 * </pre>
 */
public final class DevOnlyExecWorker {

    static final String PAYLOAD_READ = "PAYLOAD_READ";

    static final String PAYLOAD_DIGEST = "PAYLOAD_DIGEST";

    private final DevOnlyExecTaskStore tasks;

    private final RawPayloadStore payloads;

    private final SinglePassPipeline pipeline;

    private final PayloadDigestCheck digests;

    private final DevOnlyExecWorkerId workerId;

    private final String sourceName;

    private final Clock clock;

    private volatile boolean stopped;

    public DevOnlyExecWorker(
            DevOnlyExecTaskStore tasks,
            RawPayloadStore payloads,
            SinglePassPipeline pipeline,
            PayloadDigestCheck digests,
            String sourceName,
            Clock clock) {
        if (tasks == null || payloads == null || pipeline == null || digests == null || clock == null) {
            throw new IllegalArgumentException("执行依赖不能为空");
        }
        if (sourceName == null || sourceName.isBlank()) {
            throw new IllegalArgumentException("来源名称不能为空");
        }
        this.tasks = tasks;
        this.payloads = payloads;
        this.pipeline = pipeline;
        this.digests = digests;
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
        RawPayloadReadResult read;
        try {
            read = payloads.read(claimed.rawPayloadRef());
        } catch (RuntimeException ignored) {
            return finishWithoutPipeline(claimed, PAYLOAD_READ, "按引用读取失败", null, null);
        }
        if (!(read instanceof RawPayloadReadResult.Found found)) {
            return finishWithoutPipeline(claimed, PAYLOAD_READ, "按引用读取失败", null, null);
        }
        byte[] payload = found.payload();
        byte[] sha256;
        try {
            sha256 = PayloadSha256.digest(payload);
        } catch (RuntimeException ignored) {
            return finishWithoutPipeline(claimed, PAYLOAD_DIGEST, "摘要校验失败", payload.length, null);
        }
        PayloadDigestExpectation expected;
        try {
            expected = digests.expectedFor(claimed.rawPayloadRef());
        } catch (RuntimeException ignored) {
            return finishWithoutPipeline(claimed, PAYLOAD_DIGEST, "摘要校验失败", payload.length, sha256);
        }
        if (expected == null || !expected.matches(payload.length, sha256)) {
            return finishWithoutPipeline(claimed, PAYLOAD_DIGEST, "读回长度或摘要不一致", payload.length, sha256);
        }
        PipelineExecutionResult pipelineResult = pipeline.execute(new PipelineInput(payload, sourceName));
        return finishPipeline(claimed, pipelineResult, payload.length, sha256);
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
}
