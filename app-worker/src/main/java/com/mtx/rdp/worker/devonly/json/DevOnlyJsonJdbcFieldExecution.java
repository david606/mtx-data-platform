package com.mtx.rdp.worker.devonly.json;

import com.mtx.rdp.core.contract.ContractFamilyId;
import com.mtx.rdp.core.contract.ContractVersionUniqueness;
import com.mtx.rdp.core.contract.ContractVersionUniquenessQuery;
import com.mtx.rdp.core.contract.ContractVersionUniquenessResult;
import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.pipeline.devonly.DevOnlyFieldMapping;
import com.mtx.rdp.pipeline.devonly.DevOnlyJsonFieldOutcome;
import com.mtx.rdp.pipeline.devonly.DevOnlyJsonFieldPass;
import com.mtx.rdp.pipeline.devonly.DevOnlyJsonFieldRequest;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonCompleteResult;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonLockResult;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskCompletion;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskLoaded;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * DEV_ONLY JSON 字段任务：在已领取的 RUNNING 任务上锁定、执行 Pipeline，并在同一 JDBC 事务内完成登记与完成写入。
 */
public final class DevOnlyJsonJdbcFieldExecution {

    private final DevOnlyJsonFieldPass pass = new DevOnlyJsonFieldPass();

    /**
     * 锁定并执行一次字段处理。连接由 {@link DevOnlyJsonTaskStore} 持有；不在此另行提交。
     */
    public DevOnlyJsonJdbcExecuteResult execute(
            DevOnlyJsonTaskStore store, String taskId, String workerId, Instant finishedAt) {
        if (store == null) {
            throw new IllegalArgumentException("任务存储不能为空");
        }
        if (taskId == null || taskId.isBlank() || workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("taskId 与 workerId 不能为空");
        }
        if (finishedAt == null) {
            throw new IllegalArgumentException("完成时间不能为空");
        }
        DevOnlyJsonLockResult lock = store.lockForExecute(taskId, workerId);
        if (lock instanceof DevOnlyJsonLockResult.Locked locked) {
            return executeLocked(store, locked.task(), workerId, finishedAt);
        }
        if (lock instanceof DevOnlyJsonLockResult.DefiniteFailure failure) {
            return new DevOnlyJsonJdbcExecuteResult.LockFailure(failure.reason(), failure.connectionReusable());
        }
        return new DevOnlyJsonJdbcExecuteResult.LockFailure("未能锁定任务", true);
    }

    private DevOnlyJsonJdbcExecuteResult executeLocked(
            DevOnlyJsonTaskStore store, DevOnlyJsonTaskLoaded loaded, String workerId, Instant finishedAt) {
        ContractVersionUniquenessResult resolved = ContractVersionUniqueness.resolve(
                new ContractVersionUniquenessQuery(
                        loaded.snapshotCopy().snapshotId(),
                        loaded.snapshotCopy().externalVersion(),
                        InternalContractVersionId.absent(),
                        ContractFamilyId.of(loaded.snapshotCopy().contractFamilyId()),
                        loaded.snapshotCopy().entries()));
        if (!(resolved instanceof ContractVersionUniquenessResult.Resolved unique)) {
            DevOnlyJsonTaskCompletion completion = new DevOnlyJsonTaskCompletion(
                    ExecTaskStatus.SUCCEEDED,
                    finishedAt,
                    Optional.of("UNRESOLVED"),
                    Optional.of(ContractVersionUniquenessResult.CONTRACT_VERSION_UNRESOLVED),
                    Optional.empty());
            return complete(store, loaded.taskId(), workerId, completion, Optional.empty());
        }
        DevOnlyJsonFieldRequest request = toRequest(loaded, InternalContractVersionId.of(unique.contractVersionId()));
        DevOnlyJdbcFieldIdentityRegistry registry = new DevOnlyJdbcFieldIdentityRegistry(store, loaded.taskId());
        DevOnlyJsonFieldOutcome outcome;
        try {
            outcome = pass.execute(request, registry);
        } catch (DevOnlyJsonJdbcPersistenceException exception) {
            return new DevOnlyJsonJdbcExecuteResult.PersistenceFailure(
                    exception.getMessage(), exception.connectionReusable(), exception.commitUnknown());
        }
        DevOnlyJsonTaskCompletion completion = completionFromOutcome(outcome, finishedAt);
        return complete(store, loaded.taskId(), workerId, completion, Optional.of(outcome));
    }

    private DevOnlyJsonJdbcExecuteResult complete(
            DevOnlyJsonTaskStore store,
            String taskId,
            String workerId,
            DevOnlyJsonTaskCompletion completion,
            Optional<DevOnlyJsonFieldOutcome> outcome) {
        DevOnlyJsonCompleteResult complete = store.complete(taskId, workerId, completion);
        if (complete instanceof DevOnlyJsonCompleteResult.Completed finished) {
            if (outcome.isPresent()) {
                return new DevOnlyJsonJdbcExecuteResult.Succeeded(finished, outcome.get());
            }
            return new DevOnlyJsonJdbcExecuteResult.Unresolved(finished);
        }
        if (complete instanceof DevOnlyJsonCompleteResult.CommitUnknown unknown) {
            return new DevOnlyJsonJdbcExecuteResult.PersistenceFailure(unknown.reason(), unknown.connectionReusable(), true);
        }
        if (complete instanceof DevOnlyJsonCompleteResult.DefiniteFailure failure) {
            return new DevOnlyJsonJdbcExecuteResult.PersistenceFailure(failure.reason(), failure.connectionReusable(), false);
        }
        return new DevOnlyJsonJdbcExecuteResult.PersistenceFailure("完成结果未知", true, false);
    }

    private static DevOnlyJsonFieldRequest toRequest(
            DevOnlyJsonTaskLoaded loaded, InternalContractVersionId contractVersionId) {
        List<DevOnlyFieldMapping> mappings = new ArrayList<>();
        loaded.snapshotCopy()
                .fieldMappings()
                .forEach(copy -> mappings.add(new DevOnlyFieldMapping(
                        copy.sourceFieldPath(),
                        copy.proposedType(),
                        copy.mappingVersionId(),
                        copy.allowsNormalization())));
        return new DevOnlyJsonFieldRequest(
                loaded.devOnly(),
                loaded.rawPayload(),
                loaded.rawPayloadRef(),
                loaded.snapshotCopy().snapshotId(),
                contractVersionId,
                loaded.fieldPath(),
                mappings,
                loaded.taskId(),
                loaded.observedAt());
    }

    static DevOnlyJsonTaskCompletion completionFromOutcome(DevOnlyJsonFieldOutcome outcome, Instant finishedAt) {
        return switch (outcome) {
            case DevOnlyJsonFieldOutcome.Registered ignored -> new DevOnlyJsonTaskCompletion(
                    ExecTaskStatus.SUCCEEDED,
                    finishedAt,
                    Optional.of("REGISTERED"),
                    Optional.empty(),
                    Optional.empty());
            case DevOnlyJsonFieldOutcome.NotScalar notScalar -> new DevOnlyJsonTaskCompletion(
                    ExecTaskStatus.SUCCEEDED,
                    finishedAt,
                    Optional.of(notScalar.valueKind()),
                    Optional.empty(),
                    Optional.empty());
            case DevOnlyJsonFieldOutcome.Rejected rejected -> new DevOnlyJsonTaskCompletion(
                    ExecTaskStatus.SUCCEEDED,
                    finishedAt,
                    Optional.of("REJECTED"),
                    Optional.of(rejected.reason()),
                    Optional.empty());
        };
    }

    /**
     * 一次 JDBC 字段执行的结果。
     */
    public sealed interface DevOnlyJsonJdbcExecuteResult
            permits DevOnlyJsonJdbcExecuteResult.Succeeded,
                    DevOnlyJsonJdbcExecuteResult.Unresolved,
                    DevOnlyJsonJdbcExecuteResult.PersistenceFailure,
                    DevOnlyJsonJdbcExecuteResult.LockFailure {

        record Succeeded(DevOnlyJsonCompleteResult.Completed complete, DevOnlyJsonFieldOutcome outcome)
                implements DevOnlyJsonJdbcExecuteResult {
        }

        record Unresolved(DevOnlyJsonCompleteResult.Completed complete) implements DevOnlyJsonJdbcExecuteResult {
        }

        record PersistenceFailure(String reason, boolean connectionReusable, boolean commitUnknown)
                implements DevOnlyJsonJdbcExecuteResult {
        }

        record LockFailure(String reason, boolean connectionReusable) implements DevOnlyJsonJdbcExecuteResult {
        }
    }
}