package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.contract.ContractVersionUniqueness;
import com.mtx.rdp.core.contract.ContractVersionUniquenessQuery;
import com.mtx.rdp.core.contract.ContractVersionUniquenessResult;
import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.InMemoryIdentityRegistry;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 独立的 DEV_ONLY 本地演示运行器。
 * <pre>
 * 1. 未接入 DevOnlyExecWorker，也不领取 MySQL 中的执行任务。
 * 2. 快照注册、发布和读取只存在于这一个运行环境，不是持久化配置中心。
 * 3. 任务提交只选择已发布快照的 snapshotId，并复制当时的快照版本。执行不再读取注册表。
 * 4. 契约版本不能唯一解析时结果是 CONTRACT_VERSION_UNRESOLVED，不提取，也不写成 UNMAPPED。
 * 5. 字段 UNMAPPED、映射 CONFLICT、非法 JSON、非标量和观察 Conflict 都是任务成功后的处理结果。
 * 6. 同一个运行环境共用一个进程内登记器。它不跨进程，重启后也不能恢复。登记没有事务回滚。
 * </pre>
 */
public final class DevOnlyJsonFieldRuntime {

    private final DevOnlyJsonFieldExecutor executor;

    private final InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();

    private final ConcurrentHashMap<String, DevOnlyFixedSnapshot> snapshots = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<String, Slot> tasks = new ConcurrentHashMap<>();

    private final ArrayDeque<String> pending = new ArrayDeque<>();

    public DevOnlyJsonFieldRuntime() {
        this(new DevOnlyJsonFieldPass()::execute);
    }

    DevOnlyJsonFieldRuntime(DevOnlyJsonFieldExecutor executor) {
        if (executor == null) {
            throw new IllegalArgumentException("DEV_ONLY 执行器不能为空");
        }
        this.executor = executor;
    }

    /**
     * 注册一份测试快照。已有 snapshotId 不能覆盖。保存的状态是已注册。
     */
    public synchronized SnapshotRegisterResult registerSnapshot(DevOnlyFixedSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("DEV_ONLY 快照不能为空");
        }
        if (snapshots.containsKey(snapshot.snapshotId())) {
            return new SnapshotRegisterResult.Rejected("相同 snapshotId 不能覆盖已有快照");
        }
        DevOnlyFixedSnapshot registered = snapshot.asRegistered();
        snapshots.put(registered.snapshotId(), registered);
        return new SnapshotRegisterResult.Registered(registered.snapshotId(), registered.snapshotRevision());
    }

    /**
     * 发布已注册快照。发布不改内容，也不改版本标识。
     */
    public synchronized SnapshotPublishResult publishSnapshot(String snapshotId) {
        DevOnlyFixedSnapshot current = snapshots.get(snapshotId);
        if (current == null) {
            return new SnapshotPublishResult.Rejected("快照不存在");
        }
        if (current.status() == DevOnlySnapshotStatus.PUBLISHED) {
            return new SnapshotPublishResult.Published(current.snapshotId(), current.snapshotRevision());
        }
        DevOnlyFixedSnapshot published = current.asPublished();
        snapshots.put(published.snapshotId(), published);
        return new SnapshotPublishResult.Published(published.snapshotId(), published.snapshotRevision());
    }

    /**
     * 读取当前运行环境中的快照副本。没有该快照时为空。
     */
    public synchronized Optional<DevOnlyFixedSnapshot> findSnapshot(String snapshotId) {
        DevOnlyFixedSnapshot found = snapshots.get(snapshotId);
        if (found == null) {
            return Optional.empty();
        }
        return Optional.of(found.copy());
    }

    /**
     * 选择一份已发布快照并保存任务。此时不解析 JSON，也不登记。
     */
    public synchronized SubmitResult submit(DevOnlyJsonTaskSubmission submission) {
        if (submission == null) {
            throw new IllegalArgumentException("DEV_ONLY 任务不能为空");
        }
        if (!submission.devOnly()) {
            return new SubmitResult.Rejected("只允许 DEV_ONLY 请求");
        }
        DevOnlyFixedSnapshot published = snapshots.get(submission.snapshotId());
        if (published == null || published.status() != DevOnlySnapshotStatus.PUBLISHED) {
            return new SubmitResult.Rejected("只能选择已发布快照");
        }
        if (tasks.containsKey(submission.taskId())) {
            return new SubmitResult.Rejected("任务已存在");
        }
        tasks.put(submission.taskId(), new Slot(submission, published.copy()));
        pending.add(submission.taskId());
        return new SubmitResult.Accepted(submission.taskId());
    }

    /**
     * 领取最早的 PENDING 任务并改为 RUNNING。不执行字段处理。
     */
    public synchronized ClaimResult claim(String workerId) {
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("领取者不能为空");
        }
        while (!pending.isEmpty()) {
            String taskId = pending.removeFirst();
            Slot slot = tasks.get(taskId);
            if (slot != null && slot.status == ExecTaskStatus.PENDING && slot.status.canMoveTo(ExecTaskStatus.RUNNING)) {
                slot.status = ExecTaskStatus.RUNNING;
                slot.workerId = workerId;
                return new ClaimResult.Claimed(taskId);
            }
        }
        return new ClaimResult.None();
    }

    /**
     * 执行已经领取的任务。只使用提交时复制的快照，不回读注册表。
     */
    public synchronized DevOnlyJsonFieldTaskView execute(String taskId, String workerId) {
        Slot slot = required(taskId);
        if (slot.status != ExecTaskStatus.RUNNING) {
            throw new IllegalStateException("只有 RUNNING 任务可以执行");
        }
        if (workerId == null || !workerId.equals(slot.workerId)) {
            throw new IllegalStateException("领取者与执行者不一致");
        }
        try {
            ContractVersionUniquenessResult resolved = ContractVersionUniqueness.resolve(new ContractVersionUniquenessQuery(
                    slot.snapshot.snapshotId(),
                    slot.snapshot.externalVersion(),
                    InternalContractVersionId.absent(),
                    slot.snapshot.contractFamilyId(),
                    slot.snapshot.entries()));
            if (!(resolved instanceof ContractVersionUniquenessResult.Resolved unique)) {
                slot.resolutionFailure = ContractVersionUniquenessResult.CONTRACT_VERSION_UNRESOLVED;
                slot.status = ExecTaskStatus.SUCCEEDED;
                return view(slot);
            }
            DevOnlyJsonFieldRequest resolvedRequest = new DevOnlyJsonFieldRequest(
                    true,
                    slot.submission.rawPayload(),
                    slot.submission.rawPayloadRef(),
                    slot.snapshot.snapshotId(),
                    InternalContractVersionId.of(unique.contractVersionId()),
                    slot.submission.fieldPath(),
                    slot.snapshot.fieldMappings(),
                    slot.submission.taskId(),
                    slot.submission.observedAt());
            slot.outcome = executor.execute(resolvedRequest, new InMemoryDevOnlyFieldIdentityRegistry(registry));
            if (!slot.status.canMoveTo(ExecTaskStatus.SUCCEEDED)) {
                throw new IllegalStateException("任务状态不能完成");
            }
            slot.status = ExecTaskStatus.SUCCEEDED;
        } catch (RuntimeException exception) {
            if (!slot.status.canMoveTo(ExecTaskStatus.FAILED)) {
                throw exception;
            }
            slot.outcome = null;
            slot.failureReason = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
            slot.status = ExecTaskStatus.FAILED;
        }
        return view(slot);
    }

    /**
     * 当前运行环境的进程内登记器。重启后不可恢复。
     */
    InMemoryIdentityRegistry registry() {
        return registry;
    }

    /**
     * 按 taskId 查询。没有该任务时为空。
     */
    public synchronized Optional<DevOnlyJsonFieldTaskView> find(String taskId) {
        Slot slot = tasks.get(taskId);
        if (slot == null) {
            return Optional.empty();
        }
        return Optional.of(view(slot));
    }

    private Slot required(String taskId) {
        Slot slot = tasks.get(taskId);
        if (slot == null) {
            throw new IllegalArgumentException("任务不存在");
        }
        return slot;
    }

    private static DevOnlyJsonFieldTaskView view(Slot slot) {
        Optional<String> extraction = Optional.empty();
        Optional<Presence> presence = Optional.empty();
        Optional<FieldExecutionStatus> fieldStatus = Optional.empty();
        Optional<String> observation = Optional.empty();
        Optional<String> normalization = Optional.empty();
        Optional<String> rejection = Optional.empty();
        boolean passthrough = false;
        if (slot.resolutionFailure != null) {
            extraction = Optional.of("UNRESOLVED");
            rejection = Optional.of(slot.resolutionFailure);
        } else if (slot.outcome instanceof DevOnlyJsonFieldOutcome.Registered registered) {
            extraction = Optional.of("REGISTERED");
            presence = Optional.of(registered.presence());
            fieldStatus = Optional.of(registered.executionStatus());
            observation = Optional.of(resultName(registered.observation()));
            normalization = registered.normalization().map(DevOnlyJsonFieldRuntime::resultName);
            passthrough = registered.normalization().isPresent();
        } else if (slot.outcome instanceof DevOnlyJsonFieldOutcome.NotScalar notScalar) {
            extraction = Optional.of(notScalar.valueKind());
        } else if (slot.outcome instanceof DevOnlyJsonFieldOutcome.Rejected rejected) {
            extraction = Optional.of("REJECTED");
            rejection = Optional.of(rejected.reason());
        }
        return new DevOnlyJsonFieldTaskView(
                slot.submission.taskId(),
                slot.status,
                extraction,
                presence,
                fieldStatus,
                observation,
                normalization,
                rejection,
                Optional.ofNullable(slot.failureReason),
                passthrough,
                slot.snapshot.snapshotId(),
                slot.snapshot.snapshotRevision());
    }

    private static String resultName(ObservationRegisterResult result) {
        return result.getClass().getSimpleName();
    }

    private static String resultName(NormalizationRegisterResult result) {
        return result.getClass().getSimpleName();
    }

    private static final class Slot {

        private final DevOnlyJsonTaskSubmission submission;

        private final DevOnlyFixedSnapshot snapshot;

        private ExecTaskStatus status = ExecTaskStatus.PENDING;

        private String workerId;

        private DevOnlyJsonFieldOutcome outcome;

        private String resolutionFailure;

        private String failureReason;

        private Slot(DevOnlyJsonTaskSubmission submission, DevOnlyFixedSnapshot snapshot) {
            this.submission = submission;
            this.snapshot = snapshot;
        }
    }

    /**
     * 快照注册结果。
     */
    public sealed interface SnapshotRegisterResult
            permits SnapshotRegisterResult.Registered, SnapshotRegisterResult.Rejected {

        record Registered(String snapshotId, String snapshotRevision) implements SnapshotRegisterResult {
        }

        record Rejected(String reason) implements SnapshotRegisterResult {
        }
    }

    /**
     * 快照发布结果。
     */
    public sealed interface SnapshotPublishResult
            permits SnapshotPublishResult.Published, SnapshotPublishResult.Rejected {

        record Published(String snapshotId, String snapshotRevision) implements SnapshotPublishResult {
        }

        record Rejected(String reason) implements SnapshotPublishResult {
        }
    }

    /**
     * 提交结果。
     */
    public sealed interface SubmitResult permits SubmitResult.Accepted, SubmitResult.Rejected {

        record Accepted(String taskId) implements SubmitResult {
        }

        record Rejected(String reason) implements SubmitResult {
        }
    }

    /**
     * 领取结果。
     */
    public sealed interface ClaimResult permits ClaimResult.Claimed, ClaimResult.None {

        record Claimed(String taskId) implements ClaimResult {
        }

        record None() implements ClaimResult {
        }
    }

    @FunctionalInterface
    interface DevOnlyJsonFieldExecutor {

        DevOnlyJsonFieldOutcome execute(DevOnlyJsonFieldRequest request, DevOnlyFieldIdentityRegistry registry);
    }
}
