package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.exec.ExecCreateResult;
import com.mtx.rdp.core.exec.ExecTaskDraft;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadStore;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.pipeline.SinglePassPipeline;
import com.mtx.rdp.worker.payload.RawPayloadRoundTrip;
import com.mtx.rdp.worker.payload.RawPayloadRoundTripResult;
import com.mtx.rdp.writer.exec.DevOnlyExecRead;
import com.mtx.rdp.writer.exec.DevOnlyExecSnapshot;
import com.mtx.rdp.writer.exec.DevOnlyExecTaskStore;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrity;
import com.mtx.rdp.writer.payload.DevOnlyRawPayloadIntegrityReader;
import java.time.Clock;
import java.util.Arrays;
import java.util.Optional;

/**
 * 手动 DEV_ONLY 验收。不由 Spring Boot 启动，也不删除已经写入的行。
 * <pre>
 * 1. 未显式启用、环境不对或执行连接不是本机 mtx_rdp_dev_only 时，不保存原文，也不创建任务。
 * 2. 请求键已存在时停止。不覆盖，也不把已有行当成这次任务。
 * 3. 原文保存和读回走现有 RawPayloadRoundTrip。提交结果未知时不再写入。
 * 4. 往返一致后，用同一次完整性读取核对调用方原始字节、读回正文、长度和 SHA-256。
 *    四者不一致则停止，不创建任务。这次核对不依赖 Worker 再查摘要。
 * 5. 相同参数必须得到已有任务，不同参数必须得到冲突。任一不符合就停止，不领取。
 * 6. 只通过带请求键的 DevOnlyExecEntry.runOnce 执行。领取或完成提交结果未知时不再次执行。
 * </pre>
 */
public final class DevOnlyExecAcceptance {

    static final String SOURCE_NAME = "dev-only-exec-acceptance";

    private static final String CONFLICT_TASK_TYPE = "dev-only-accept-conflict";

    private static final String ALTERNATE_TASK_TYPE = "dev-only-accept";

    public DevOnlyExecAcceptanceReport run(Command command) {
        if (command == null) {
            throw new IllegalArgumentException("验收命令不能为空");
        }
        DevOnlyExecAcceptanceReport blocked = guard(command);
        if (blocked != null) {
            return blocked;
        }
        DevOnlyExecAcceptanceReport occupied = requireAbsent(command);
        if (occupied != null) {
            return occupied;
        }
        Saved saved = save(command);
        if (saved.report() != null) {
            return saved.report();
        }
        Optional<DevOnlyExecAcceptanceReport> created = createAndProve(command, saved.reference());
        if (created.isPresent()) {
            return created.get();
        }
        return execute(command);
    }

    private DevOnlyExecAcceptanceReport guard(Command command) {
        if (!command.explicitlyEnabled()) {
            return report(DevOnlyExecAcceptanceReport.Stage.DISABLED, "未显式启用 DEV_ONLY 验收",
                    false, null, true, command.requestKey(), null);
        }
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyExecLaunchGuard.decide(
                true, command.placement(), command.scope(), command.host(), command.port(), command.database());
        if (!decision.allowed()) {
            return report(DevOnlyExecAcceptanceReport.Stage.REJECTED, decision.reason(),
                    false, null, true, command.requestKey(), null);
        }
        if (command.requestKey() == null || command.requestKey().isEmpty()) {
            return stop("请求键不能为空", true, command.requestKey(), false, null, null);
        }
        if (command.taskType() == null || command.taskType().isEmpty()) {
            return stop("任务类型不能为空", true, command.requestKey(), false, null, null);
        }
        if (command.payload() == null) {
            return stop("未提供测试原文", true, command.requestKey(), false, null, null);
        }
        DevOnlyExecLaunchGuard.Decision target = DevOnlyJdbcTarget.inspect(command.tasks().executionConnection());
        if (!target.allowed()) {
            return report(DevOnlyExecAcceptanceReport.Stage.REJECTED, target.reason(),
                    false, null, true, command.requestKey(), null);
        }
        return null;
    }

    private DevOnlyExecAcceptanceReport requireAbsent(Command command) {
        DevOnlyExecRead current = command.tasks().readSnapshot(command.requestKey());
        if (current instanceof DevOnlyExecRead.Ready) {
            return stop("请求键已存在，不覆盖也不复用", current.connectionReusable(), command.requestKey(),
                    false, null, null);
        }
        if (current instanceof DevOnlyExecRead.Unavailable unavailable) {
            return stop(unavailable.detail(), unavailable.connectionReusable(), command.requestKey(), false, null, null);
        }
        if (!current.connectionReusable()) {
            return stop("查询后连接不可继续复用", false, command.requestKey(), false, null, null);
        }
        return null;
    }

    private Saved save(Command command) {
        RawPayloadRoundTripResult checked = new RawPayloadRoundTrip().check(command.payload(), command.payloads());
        if (checked instanceof RawPayloadRoundTripResult.Matched matched) {
            String integrity = integrityMatches(command, matched.reference());
            if (integrity != null) {
                return Saved.stopped(stop(integrity, true, command.requestKey(), false, null, null));
            }
            return new Saved(matched.reference(), null);
        }
        if (checked instanceof RawPayloadRoundTripResult.CommitUnknown unknown) {
            return Saved.stopped(stop(unknown.detail(), false, command.requestKey(), false, null, null));
        }
        if (checked instanceof RawPayloadRoundTripResult.ConnectionDiscarded) {
            return Saved.stopped(stop("原文已提交但连接不可继续复用", false, command.requestKey(), false, null, null));
        }
        return Saved.stopped(stop(detailOf(checked), reusable(checked), command.requestKey(), false, null, null));
    }

    private Optional<DevOnlyExecAcceptanceReport> createAndProve(Command command, RawPayloadRef reference) {
        ExecTaskDraft draft = new ExecTaskDraft(command.requestKey(), command.taskType(), reference);
        ExecCreateResult created = command.tasks().create(draft, command.clock().instant());
        if (!(created instanceof ExecCreateResult.Created) || !created.connectionReusable()) {
            return Optional.of(stopCreate(command, created, "任务创建没有得到新行"));
        }
        ExecCreateResult again = command.tasks().create(draft, command.clock().instant());
        if (!(again instanceof ExecCreateResult.Existing) || !again.connectionReusable()) {
            return Optional.of(stopCreate(command, again, "相同参数没有返回已有任务"));
        }
        ExecTaskDraft other = new ExecTaskDraft(
                command.requestKey(), otherTaskType(command.taskType()), reference);
        ExecCreateResult conflict = command.tasks().create(other, command.clock().instant());
        if (!(conflict instanceof ExecCreateResult.Conflict matched)
                || !matched.requestKey().equals(command.requestKey())
                || !conflict.connectionReusable()) {
            return Optional.of(stopCreate(command, conflict, "不同参数没有返回冲突"));
        }
        return Optional.empty();
    }

    private String integrityMatches(Command command, RawPayloadRef reference) {
        DevOnlyRawPayloadIntegrity read;
        try {
            read = command.integrity().readIntegrity(reference);
        } catch (RuntimeException ignored) {
            return "原文完整性读取失败";
        }
        if (!(read instanceof DevOnlyRawPayloadIntegrity.Present present)) {
            return "原文完整性读取没有同时得到正文、长度和摘要";
        }
        byte[] sample = command.payload();
        if (!Arrays.equals(sample, present.payload())) {
            return "读回正文与调用方原文不一致";
        }
        if (present.payloadLength() == null || present.payloadLength() != sample.length) {
            return "读回长度与调用方原文不一致";
        }
        byte[] sampleSha256 = PayloadSha256.digest(sample);
        if (present.payloadSha256() == null || !Arrays.equals(sampleSha256, present.payloadSha256())) {
            return "读回摘要与调用方原文不一致";
        }
        return null;
    }

    private DevOnlyExecAcceptanceReport execute(Command command) {
        PayloadDigestExpectation expectation = new PayloadDigestExpectation(
                command.payload().length, PayloadSha256.digest(command.payload()));
        DevOnlyExecWorker worker = new DevOnlyExecWorker(
                command.tasks(),
                command.integrity(),
                command.pipeline(),
                SOURCE_NAME,
                command.clock());
        DevOnlyExecRunResult run = DevOnlyExecEntry.runOnce(
                true,
                command.placement(),
                command.scope(),
                command.host(),
                command.port(),
                command.database(),
                worker,
                command.requestKey());
        if (run.kind() == DevOnlyExecRunResult.Kind.CLAIM_COMMIT_UNKNOWN
                || run.kind() == DevOnlyExecRunResult.Kind.COMPLETE_COMMIT_UNKNOWN) {
            return stop(run.detail(), false, command.requestKey(), run.pipelineInvoked(), run.pipelineOutcome(), null);
        }
        if (run.kind() != DevOnlyExecRunResult.Kind.PIPELINE_SUCCEEDED
                && run.kind() != DevOnlyExecRunResult.Kind.PIPELINE_FAILED
                && run.kind() != DevOnlyExecRunResult.Kind.DIGEST_FAILED
                && run.kind() != DevOnlyExecRunResult.Kind.READ_FAILED) {
            return stop(run.detail(), true, command.requestKey(), run.pipelineInvoked(), run.pipelineOutcome(), null);
        }
        DevOnlyExecRead read = command.tasks().readSnapshot(command.requestKey());
        if (!(read instanceof DevOnlyExecRead.Ready ready) || !ready.connectionReusable()) {
            return stop("执行后的只读观察失败", read.connectionReusable(), command.requestKey(),
                    run.pipelineInvoked(), run.pipelineOutcome(), null);
        }
        if (!consistent(run, ready.snapshot(), expectation, worker.workerId().text())) {
            return stop("观察结果与执行结果不一致", true, command.requestKey(),
                    run.pipelineInvoked(), run.pipelineOutcome(), ready.snapshot());
        }
        DevOnlyExecAcceptanceReport.Stage stage = run.kind() == DevOnlyExecRunResult.Kind.PIPELINE_SUCCEEDED
                ? DevOnlyExecAcceptanceReport.Stage.VERIFIED
                : DevOnlyExecAcceptanceReport.Stage.OBSERVED;
        String detail = stage == DevOnlyExecAcceptanceReport.Stage.VERIFIED
                ? "完成结果与只读观察一致"
                : "失败结果与只读观察一致";
        return report(stage, detail, run.pipelineInvoked(), run.pipelineOutcome(), true, command.requestKey(),
                ready.snapshot());
    }

    private boolean consistent(
            DevOnlyExecRunResult run,
            DevOnlyExecSnapshot snapshot,
            PayloadDigestExpectation expectation,
            String workerId) {
        if (!workerId.equals(snapshot.workerId()) || !snapshot.attemptPresent()) {
            return false;
        }
        if (run.kind() == DevOnlyExecRunResult.Kind.PIPELINE_SUCCEEDED) {
            return "SUCCEEDED".equals(snapshot.status())
                    && "SUCCEEDED".equals(snapshot.outcome())
                    && PipelineOutcome.SUCCEEDED.name().equals(snapshot.pipelineOutcome())
                    && snapshot.failureCategory() == null
                    && expectation.matches(snapshot.payloadLength() == null ? -1 : snapshot.payloadLength(),
                            snapshot.payloadSha256());
        }
        if (run.kind() == DevOnlyExecRunResult.Kind.PIPELINE_FAILED) {
            String outcome = run.pipelineOutcome().name();
            return "FAILED".equals(snapshot.status())
                    && "FAILED".equals(snapshot.outcome())
                    && outcome.equals(snapshot.failureCategory())
                    && outcome.equals(snapshot.pipelineOutcome())
                    && expectation.matches(snapshot.payloadLength() == null ? -1 : snapshot.payloadLength(),
                            snapshot.payloadSha256());
        }
        if (run.kind() == DevOnlyExecRunResult.Kind.DIGEST_FAILED) {
            return failed(snapshot, DevOnlyExecWorker.PAYLOAD_DIGEST)
                    && snapshot.pipelineOutcome() == null
                    && snapshot.payloadSha256() != null
                    && !expectation.matches(snapshot.payloadLength() == null ? -1 : snapshot.payloadLength(),
                            snapshot.payloadSha256());
        }
        return failed(snapshot, DevOnlyExecWorker.PAYLOAD_READ)
                && snapshot.pipelineOutcome() == null
                && snapshot.payloadLength() == null
                && snapshot.payloadSha256() == null;
    }

    private static boolean failed(DevOnlyExecSnapshot snapshot, String category) {
        return "FAILED".equals(snapshot.status())
                && "FAILED".equals(snapshot.outcome())
                && category.equals(snapshot.failureCategory());
    }

    private DevOnlyExecAcceptanceReport stopCreate(Command command, ExecCreateResult result, String detail) {
        if (result instanceof ExecCreateResult.CommitUnknown unknown) {
            return stop(unknown.detail(), false, command.requestKey(), false, null, null);
        }
        return stop(detail, result.connectionReusable(), command.requestKey(), false, null, null);
    }

    private static String otherTaskType(String taskType) {
        if (CONFLICT_TASK_TYPE.equals(taskType)) {
            return ALTERNATE_TASK_TYPE;
        }
        return CONFLICT_TASK_TYPE;
    }

    private static String detailOf(RawPayloadRoundTripResult result) {
        if (result instanceof RawPayloadRoundTripResult.Mismatch mismatch) {
            return mismatch.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.ReadFailed failed) {
            return failed.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.SaveFailed failed) {
            return failed.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.RejectedBeforeSave rejected) {
            return rejected.detail();
        }
        return "原文读回没有通过";
    }

    private static boolean reusable(RawPayloadRoundTripResult result) {
        if (result instanceof RawPayloadRoundTripResult.SaveFailed failed) {
            return failed.connectionReusable();
        }
        return true;
    }

    private static DevOnlyExecAcceptanceReport stop(
            String detail,
            boolean connectionReusable,
            String requestKey,
            boolean pipelineInvoked,
            PipelineOutcome pipelineOutcome,
            DevOnlyExecSnapshot snapshot) {
        return report(DevOnlyExecAcceptanceReport.Stage.STOPPED, detail, pipelineInvoked, pipelineOutcome,
                connectionReusable, requestKey, snapshot);
    }

    private static DevOnlyExecAcceptanceReport report(
            DevOnlyExecAcceptanceReport.Stage stage,
            String detail,
            boolean pipelineInvoked,
            PipelineOutcome pipelineOutcome,
            boolean connectionReusable,
            String requestKey,
            DevOnlyExecSnapshot snapshot) {
        return new DevOnlyExecAcceptanceReport(
                stage,
                detail,
                pipelineInvoked,
                pipelineOutcome,
                connectionReusable,
                requestKey,
                snapshot == null ? null : snapshot.status(),
                snapshot == null ? null : snapshot.failureCategory(),
                snapshot == null ? null : snapshot.pipelineOutcome(),
                snapshot == null ? null : snapshot.payloadLength(),
                snapshot == null ? null : snapshot.payloadSha256());
    }

    /**
     * 一次验收所需的显式参数和已有组件。原文按调用方给出的字节处理。
     */
    public record Command(
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database,
            String requestKey,
            String taskType,
            byte[] payload,
            DevOnlyExecTaskStore tasks,
            RawPayloadStore payloads,
            DevOnlyRawPayloadIntegrityReader integrity,
            SinglePassPipeline pipeline,
            Clock clock) {

        public Command {
            if (tasks == null || payloads == null || integrity == null || pipeline == null || clock == null) {
                throw new IllegalArgumentException("验收依赖不能为空");
            }
            payload = payload == null ? null : payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload == null ? null : payload.clone();
        }
    }

    private record Saved(RawPayloadRef reference, DevOnlyExecAcceptanceReport report) {

        private static Saved stopped(DevOnlyExecAcceptanceReport report) {
            return new Saved(null, report);
        }
    }
}
