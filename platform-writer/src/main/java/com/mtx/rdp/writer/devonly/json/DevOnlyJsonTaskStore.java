package com.mtx.rdp.writer.devonly.json;

import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.standardization.ContentDigest;
import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.FieldFact;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * DEV_ONLY JSON 字段任务与快照副本的 JDBC 访问。
 * <pre>
 * 1. 只访问独立的 JSON 任务表，不读写 dev_only_exec_*。
 * 2. 连接由调用方传入。本类不打开连接，也不创建连接池。
 * 3. 仅在连接处于自动提交时自管事务。连接已有未提交事务时不执行语句。
 * 4. submit 在同一事务写入任务行与两份副本。任何一步失败整笔回滚。
 * 5. lockForExecute 开启执行事务并持有行锁。观察、标准化和 complete 在同一事务提交。
 * 6. fail 在回滚后的独立事务记失败。回滚失败或提交结果未知时不重试，也不把 RUNNING 改回 PENDING。
 * </pre>
 */
public final class DevOnlyJsonTaskStore {

    private final Connection connection;

    private boolean closed;

    /** close() 已调用过一次。无论成功或抛错，都不再重复调用。 */
    private boolean closeAttempted;

    /** close() 正常返回。抛错时保持 false，不把尝试当成已确认关闭。 */
    private boolean connectionPhysicallyClosed;

    private boolean executeTransactionOpen;

    private String executionTaskId;

    private String executionWorkerId;

    private final Map<ObservationIdentity, ObservationRegistration> observedRegistrations = new HashMap<>();

    private SubmitWritePhase submitWritePhase = SubmitWritePhase.NONE;

    public DevOnlyJsonTaskStore(Connection connection) {
        if (connection == null) {
            throw new IllegalArgumentException("连接不能为空");
        }
        this.connection = connection;
    }

    public Connection executionConnection() {
        return connection;
    }

    public DevOnlyJsonSubmitResult submit(
            DevOnlyJsonTaskSubmitDraft draft, DevOnlyJsonTaskSnapshotCopy snapshot, Instant createdAt) {
        if (draft == null || snapshot == null || createdAt == null) {
            throw new IllegalArgumentException("提交参数不能为空");
        }
        if (closed) {
            return new DevOnlyJsonSubmitResult.DefiniteFailure("连接已关闭", false);
        }
        if (!draft.devOnly()) {
            return new DevOnlyJsonSubmitResult.Rejected("只允许 DEV_ONLY 请求", connectionReusable());
        }
        if (snapshot.status() != DevOnlyJsonSnapshotCopyStatus.PUBLISHED) {
            return new DevOnlyJsonSubmitResult.Rejected("只能选择已发布快照", connectionReusable());
        }
        if (!draft.snapshotId().equals(snapshot.snapshotId())) {
            return new DevOnlyJsonSubmitResult.Rejected("任务 snapshotId 与快照副本不一致", connectionReusable());
        }
        if (executeTransactionOpen) {
            return new DevOnlyJsonSubmitResult.DefiniteFailure("执行事务未结束", connectionReusable());
        }
        if (!readyAutoCommit()) {
            if (closed) {
                return new DevOnlyJsonSubmitResult.DefiniteFailure("连接不可用", false);
            }
            return new DevOnlyJsonSubmitResult.DefiniteFailure("连接已有未提交事务，本次提交不接管", true);
        }
        if (!begin()) {
            return new DevOnlyJsonSubmitResult.DefiniteFailure("未能开始本次提交事务", false);
        }
        try {
            if (taskExists(draft.taskId())) {
                return rollbackSubmitRejected("任务已存在");
            }
            insertTask(draft, snapshot, createdAt);
            insertContractCopies(draft.taskId(), snapshot);
            insertMappingCopies(draft.taskId(), snapshot);
            return finishSubmit(new DevOnlyJsonSubmitResult.Accepted(draft.taskId(), true));
        } catch (SQLException exception) {
            if (duplicate(exception) && submitWritePhase == SubmitWritePhase.TASK) {
                return rollbackSubmitRejected("任务已存在");
            }
            if (duplicate(exception)) {
                return rollbackSubmit("提交任务失败");
            }
            return rollbackSubmit("提交任务失败");
        } catch (IllegalArgumentException exception) {
            return rollbackSubmit("快照副本字段无效");
        } finally {
            submitWritePhase = SubmitWritePhase.NONE;
        }
    }

    public DevOnlyJsonClaimResult claim(String workerId, Instant claimedAt) {
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("领取者不能为空");
        }
        if (claimedAt == null) {
            throw new IllegalArgumentException("领取时间不能为空");
        }
        if (closed) {
            return new DevOnlyJsonClaimResult.DefiniteFailure("连接已关闭", false);
        }
        if (executeTransactionOpen) {
            return new DevOnlyJsonClaimResult.DefiniteFailure("执行事务未结束", connectionReusable());
        }
        if (!readyAutoCommit()) {
            if (closed) {
                return new DevOnlyJsonClaimResult.DefiniteFailure("连接不可用", false);
            }
            return new DevOnlyJsonClaimResult.DefiniteFailure("连接已有未提交事务，本次领取不接管", true);
        }
        if (!begin()) {
            return new DevOnlyJsonClaimResult.DefiniteFailure("未能开始本次领取事务", false);
        }
        try {
            String taskId = lockPending();
            if (taskId == null) {
                return finishClaim(new DevOnlyJsonClaimResult.None(true));
            }
            if (update(DevOnlyJsonTaskSql.MARK_RUNNING, statement -> {
                        statement.setString(1, workerId);
                        statement.setTimestamp(2, Timestamp.from(claimedAt));
                        statement.setString(3, taskId);
                    })
                    != 1) {
                return rollbackClaim("领取更新影响行数不是 1");
            }
            return finishClaim(new DevOnlyJsonClaimResult.Claimed(taskId, workerId, true));
        } catch (SQLException exception) {
            return rollbackClaim("领取失败");
        }
    }

    public DevOnlyJsonLockResult lockForExecute(String taskId, String workerId) {
        if (taskId == null || taskId.isBlank() || workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("锁定参数不能为空");
        }
        if (closed) {
            return new DevOnlyJsonLockResult.DefiniteFailure("连接已关闭", false);
        }
        if (executeTransactionOpen) {
            return new DevOnlyJsonLockResult.DefiniteFailure("执行事务已经开启", connectionReusable());
        }
        if (!readyAutoCommit()) {
            if (closed) {
                return new DevOnlyJsonLockResult.DefiniteFailure("连接不可用", false);
            }
            return new DevOnlyJsonLockResult.DefiniteFailure("连接已有未提交事务，本次锁定不接管", true);
        }
        if (!begin()) {
            return new DevOnlyJsonLockResult.DefiniteFailure("未能开始执行事务", false);
        }
        try {
            DevOnlyJsonTaskLoaded loaded = lockAndLoad(taskId, workerId);
            if (loaded == null) {
                return rollbackLock("任务不存在或不是该执行者的 RUNNING 任务");
            }
            executeTransactionOpen = true;
            executionTaskId = taskId;
            executionWorkerId = workerId;
            clearObservedRegistration();
            return new DevOnlyJsonLockResult.Locked(taskId, workerId, loaded, connectionReusable());
        } catch (SQLException exception) {
            return rollbackLock("锁定任务失败");
        } catch (IllegalArgumentException exception) {
            return rollbackLock("任务行数据无效");
        }
    }

    public DevOnlyJsonCompleteResult complete(String taskId, String workerId, DevOnlyJsonTaskCompletion completion) {
        if (completion == null) {
            throw new IllegalArgumentException("完成参数不能为空");
        }
        if (!executeTransactionOpen) {
            return new DevOnlyJsonCompleteResult.DefiniteFailure("没有开启的执行事务", connectionReusable());
        }
        if (closed) {
            return new DevOnlyJsonCompleteResult.DefiniteFailure("连接已关闭", false);
        }
        try {
            int rows = update(DevOnlyJsonTaskSql.COMPLETE_TASK, statement -> bindComplete(statement, taskId, workerId, completion));
            if (rows != 1) {
                return rollbackCompleteExecution("完成更新影响行数不是 1");
            }
            executeTransactionOpen = false;
            return finishCompleteExecution();
        } catch (SQLException exception) {
            executeTransactionOpen = false;
            return rollbackCompleteExecution("完成更新失败");
        }
    }

    public DevOnlyJsonObservationWriteResult registerObservation(FieldFact fact) {
        if (fact == null) {
            throw new IllegalArgumentException("字段事实不能为空");
        }
        if (!executionWritable()) {
            return new DevOnlyJsonObservationWriteResult.DefiniteFailure("没有可写的执行事务", false);
        }
        if (!fact.taskId().equals(executionTaskId)) {
            return new DevOnlyJsonObservationWriteResult.DefiniteFailure("观察登记不属于当前执行任务", false);
        }
        try {
            DevOnlyJsonObservationWriteResult result = DevOnlyJsonIdentityCommands.insertObservation(connection, fact);
            rememberObservation(fact, result);
            return result;
        } catch (DevOnlyJsonIdentityEncodingException exception) {
            return failObservation(exception.getMessage());
        } catch (SQLException exception) {
            return failObservation("观察登记失败");
        }
    }

    public DevOnlyJsonNormalizationWriteResult registerNormalization(
            NormalizationIdentity identity, ContentDigest contentDigest, String taskId) {
        if (identity == null || contentDigest == null) {
            throw new IllegalArgumentException("标准化登记参数不能为空");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("标准化登记缺少 taskId");
        }
        if (!executionWritable()) {
            return new DevOnlyJsonNormalizationWriteResult.DefiniteFailure("没有可写的执行事务", false);
        }
        if (!taskId.equals(executionTaskId)) {
            return new DevOnlyJsonNormalizationWriteResult.Rejected("标准化登记不属于当前执行任务");
        }
        if (!normalizationAllowed(identity.observationIdentity())) {
            return new DevOnlyJsonNormalizationWriteResult.Rejected("当前执行事务的观察登记不允许标准化");
        }
        try {
            return DevOnlyJsonIdentityCommands.insertNormalization(connection, identity, contentDigest, taskId);
        } catch (DevOnlyJsonIdentityEncodingException exception) {
            return failNormalization(exception.getMessage());
        } catch (SQLException exception) {
            return failNormalization("标准化登记失败");
        }
    }

    public DevOnlyJsonFailResult fail(String taskId, String workerId, String failureReason, Instant failedAt) {
        if (taskId == null || taskId.isBlank() || workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("失败参数不能为空");
        }
        if (failedAt == null) {
            throw new IllegalArgumentException("失败时间不能为空");
        }
        if (closed) {
            return new DevOnlyJsonFailResult.DefiniteFailure("连接已关闭", false);
        }
        if (executeTransactionOpen) {
            return new DevOnlyJsonFailResult.DefiniteFailure("执行事务仍未结束", connectionReusable());
        }
        if (!readyAutoCommit()) {
            if (closed) {
                return new DevOnlyJsonFailResult.DefiniteFailure("连接不可用", false);
            }
            return new DevOnlyJsonFailResult.DefiniteFailure("连接已有未提交事务，失败记录不接管", true);
        }
        if (!begin()) {
            return new DevOnlyJsonFailResult.DefiniteFailure("未能开始失败记录事务", false);
        }
        try {
            int rows = update(DevOnlyJsonTaskSql.FAIL_TASK, statement -> {
                statement.setTimestamp(1, Timestamp.from(failedAt));
                statement.setString(2, failureReason);
                statement.setString(3, taskId);
                statement.setString(4, workerId);
            });
            if (rows != 1) {
                return rollbackFail("失败记录未更新 RUNNING 行");
            }
            return finishFail();
        } catch (SQLException exception) {
            return rollbackFail("失败记录写入失败");
        }
    }

    public Optional<DevOnlyJsonTaskLoaded> find(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        if (closed || executeTransactionOpen) {
            return Optional.empty();
        }
        if (!connectionReusable()) {
            return Optional.empty();
        }
        try {
            return Optional.of(loadTask(taskId, false));
        } catch (SQLException exception) {
            return Optional.empty();
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    public void discardExecutionTransaction() {
        if (!executeTransactionOpen || closeAttempted) {
            return;
        }
        if (!rollbackOrAbandon()) {
            executeTransactionOpen = false;
            clearObservedRegistration();
            return;
        }
        executeTransactionOpen = false;
        clearObservedRegistration();
        restoreAutoCommitAfterSuccessfulRollback();
    }

    public void discardConnection() {
        if (!closeAttempted && executeTransactionOpen) {
            if (rollbackOrAbandon()) {
                executeTransactionOpen = false;
                clearObservedRegistration();
                if (!closeAttempted) {
                    restoreAutoCommitAfterSuccessfulRollback();
                }
            } else {
                executeTransactionOpen = false;
                clearObservedRegistration();
            }
        }
        releaseConnectionPhysically();
    }

    private DevOnlyJsonTaskLoaded lockAndLoad(String taskId, String workerId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.LOCK_RUNNING)) {
            statement.setString(1, taskId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                TaskRow row = readTaskRow(rows);
                if (row.status() != ExecTaskStatus.RUNNING || !workerId.equals(row.workerId())) {
                    return null;
                }
                DevOnlyJsonTaskSnapshotCopy copy = loadSnapshotCopy(taskId, row);
                return toLoaded(row, copy);
            }
        }
    }

    private DevOnlyJsonTaskLoaded loadTask(String taskId, boolean forUpdate) throws SQLException {
        String sql = forUpdate ? DevOnlyJsonTaskSql.LOCK_RUNNING : DevOnlyJsonTaskSql.SELECT_TASK;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, taskId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalArgumentException("任务不存在");
                }
                TaskRow row = readTaskRow(rows);
                DevOnlyJsonTaskSnapshotCopy copy = loadSnapshotCopy(taskId, row);
                return toLoaded(row, copy);
            }
        }
    }

    private DevOnlyJsonTaskSnapshotCopy loadSnapshotCopy(String taskId, TaskRow row) throws SQLException {
        List<SnapshotContractVersionEntry> entries = loadContracts(taskId);
        List<DevOnlyJsonFieldMappingCopy> mappings = loadMappings(taskId);
        return new DevOnlyJsonTaskSnapshotCopy(
                row.snapshotId(),
                row.snapshotRevision(),
                row.contractFamilyId(),
                row.externalVersion(),
                entries,
                mappings,
                DevOnlyJsonSnapshotCopyStatus.PUBLISHED);
    }

    private List<SnapshotContractVersionEntry> loadContracts(String taskId) throws SQLException {
        List<SnapshotContractVersionEntry> entries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.SELECT_CONTRACTS)) {
            statement.setString(1, taskId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    entries.add(new SnapshotContractVersionEntry(
                            rows.getString(1),
                            rows.getString(2),
                            com.mtx.rdp.core.contract.ContractFamilyId.of(rows.getString(3)),
                            readExternalVersion(rows.getInt(4), rows.getString(5))));
                }
            }
        }
        return List.copyOf(entries);
    }

    private List<DevOnlyJsonFieldMappingCopy> loadMappings(String taskId) throws SQLException {
        List<DevOnlyJsonFieldMappingCopy> mappings = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.SELECT_MAPPINGS)) {
            statement.setString(1, taskId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    mappings.add(new DevOnlyJsonFieldMappingCopy(
                            rows.getString(1),
                            rows.getString(2),
                            rows.getString(3),
                            rows.getInt(4) != 0));
                }
            }
        }
        return List.copyOf(mappings);
    }

    private static DevOnlyJsonTaskLoaded toLoaded(TaskRow row, DevOnlyJsonTaskSnapshotCopy copy) {
        return new DevOnlyJsonTaskLoaded(
                row.taskId(),
                row.devOnly(),
                row.rawPayloadRef(),
                row.rawPayload(),
                row.fieldPath(),
                row.observedAt(),
                row.status(),
                row.workerId(),
                row.createdAt(),
                row.claimedAt(),
                row.finishedAt(),
                copy);
    }

    private static TaskRow readTaskRow(ResultSet rows) throws SQLException {
        String workerId = rows.getString(8);
        Timestamp claimed = rows.getTimestamp(10);
        Timestamp finished = rows.getTimestamp(11);
        return new TaskRow(
                rows.getString(1),
                rows.getInt(2) != 0,
                RawPayloadRef.fromBytes(rows.getBytes(3)),
                rows.getBytes(4),
                rows.getString(5),
                rows.getTimestamp(6).toInstant(),
                ExecTaskStatus.valueOf(rows.getString(7)),
                workerId,
                rows.getTimestamp(9).toInstant(),
                claimed == null ? null : claimed.toInstant(),
                finished == null ? null : finished.toInstant(),
                rows.getString(12),
                rows.getString(13),
                rows.getString(14),
                readExternalVersion(rows.getInt(15), rows.getString(16)));
    }

    private static ExternalContractVersion readExternalVersion(int notProvided, String text) {
        if (notProvided != 0) {
            return ExternalContractVersion.notProvided();
        }
        return ExternalContractVersion.declared(text);
    }

    private boolean taskExists(String taskId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.SELECT_TASK_EXISTS)) {
            statement.setString(1, taskId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private void insertTask(DevOnlyJsonTaskSubmitDraft draft, DevOnlyJsonTaskSnapshotCopy snapshot, Instant createdAt)
            throws SQLException {
        submitWritePhase = SubmitWritePhase.TASK;
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.INSERT_TASK)) {
            statement.setString(1, draft.taskId());
            statement.setInt(2, draft.devOnly() ? 1 : 0);
            statement.setBytes(3, draft.rawPayloadRef().toBytes());
            statement.setBytes(4, draft.rawPayload());
            statement.setString(5, draft.fieldPath());
            statement.setTimestamp(6, Timestamp.from(draft.observedAt()));
            statement.setString(7, snapshot.snapshotId());
            statement.setString(8, snapshot.snapshotRevision());
            statement.setString(9, snapshot.contractFamilyId());
            bindExternalVersion(statement, 10, 11, snapshot.externalVersion());
            statement.setTimestamp(12, Timestamp.from(createdAt));
            if (statement.executeUpdate() != 1) {
                throw new SQLException("任务插入影响行数不是 1");
            }
        }
    }

    private void insertContractCopies(String taskId, DevOnlyJsonTaskSnapshotCopy snapshot) throws SQLException {
        submitWritePhase = SubmitWritePhase.CONTRACT;
        int seq = 0;
        for (SnapshotContractVersionEntry entry : snapshot.entries()) {
            try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.INSERT_CONTRACT)) {
                statement.setString(1, taskId);
                statement.setInt(2, seq++);
                statement.setString(3, entry.snapshotId());
                statement.setString(4, entry.contractVersionId());
                statement.setString(5, entry.contractFamilyId().toString());
                bindExternalVersion(statement, 6, 7, entry.externalVersion());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("契约副本插入影响行数不是 1");
                }
            }
        }
    }

    private void insertMappingCopies(String taskId, DevOnlyJsonTaskSnapshotCopy snapshot) throws SQLException {
        submitWritePhase = SubmitWritePhase.MAPPING;
        int seq = 0;
        for (DevOnlyJsonFieldMappingCopy mapping : snapshot.fieldMappings()) {
            try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.INSERT_MAPPING)) {
                statement.setString(1, taskId);
                statement.setInt(2, seq++);
                statement.setString(3, mapping.sourceFieldPath());
                statement.setString(4, mapping.proposedType());
                statement.setString(5, mapping.mappingVersionId());
                statement.setInt(6, mapping.allowsNormalization() ? 1 : 0);
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("映射副本插入影响行数不是 1");
                }
            }
        }
    }

    private static void bindExternalVersion(PreparedStatement statement, int notProvidedIndex, int textIndex,
            ExternalContractVersion version) throws SQLException {
        if (version.isNotProvided()) {
            statement.setInt(notProvidedIndex, 1);
            statement.setNull(textIndex, Types.VARCHAR);
        } else {
            statement.setInt(notProvidedIndex, 0);
            statement.setString(textIndex, version.declaredVersion());
        }
    }

    private static void bindComplete(
            PreparedStatement statement,
            String taskId,
            String workerId,
            DevOnlyJsonTaskCompletion completion) throws SQLException {
        statement.setString(1, completion.status().name());
        statement.setTimestamp(2, Timestamp.from(completion.finishedAt()));
        statement.setString(3, completion.extractionStatus().orElse(null));
        statement.setString(4, completion.rejectionReason().orElse(null));
        statement.setString(5, completion.failureReason().orElse(null));
        statement.setString(6, taskId);
        statement.setString(7, workerId);
    }

    private String lockPending() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonTaskSql.LOCK_PENDING);
                ResultSet rows = statement.executeQuery()) {
            if (!rows.next()) {
                return null;
            }
            String taskId = rows.getString(1);
            if (rows.next()) {
                throw new SQLException("领取锁定了多行");
            }
            return taskId;
        }
    }

    private int update(String sql, Binder binder) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            return statement.executeUpdate();
        }
    }

    private boolean executionWritable() {
        return executeTransactionOpen && !closed && !closeAttempted;
    }

    private DevOnlyJsonObservationWriteResult failObservation(String detail) {
        Abort abort = abortExecution(detail);
        return new DevOnlyJsonObservationWriteResult.DefiniteFailure(abort.reason(), abort.reusable());
    }

    private DevOnlyJsonNormalizationWriteResult failNormalization(String detail) {
        Abort abort = abortExecution(detail);
        return new DevOnlyJsonNormalizationWriteResult.DefiniteFailure(abort.reason(), abort.reusable());
    }

    private Abort abortExecution(String detail) {
        String taskId = executionTaskId;
        String workerId = executionWorkerId;
        DevOnlyJsonCompleteResult rolled = rollbackCompleteExecution(detail);
        if (rolled instanceof DevOnlyJsonCompleteResult.CommitUnknown unknown) {
            return new Abort(unknown.reason(), false);
        }
        if (rolled instanceof DevOnlyJsonCompleteResult.DefiniteFailure failure && failure.connectionReusable()) {
            fail(taskId, workerId, detail, Instant.now());
            return new Abort(detail, true);
        }
        return new Abort(detail, false);
    }

    private record Abort(String reason, boolean reusable) {
    }

    private void rememberObservation(FieldFact fact, DevOnlyJsonObservationWriteResult result) {
        ObservationWriteKind kind;
        if (result instanceof DevOnlyJsonObservationWriteResult.Inserted) {
            kind = ObservationWriteKind.INSERTED;
        } else if (result instanceof DevOnlyJsonObservationWriteResult.Existing) {
            kind = ObservationWriteKind.EXISTING;
        } else if (result instanceof DevOnlyJsonObservationWriteResult.Conflict) {
            kind = ObservationWriteKind.CONFLICT;
        } else {
            return;
        }
        observedRegistrations.put(fact.observationIdentity(), new ObservationRegistration(kind, fact.executionStatus()));
    }

    private boolean normalizationAllowed(ObservationIdentity identity) {
        ObservationRegistration registration = observedRegistrations.get(identity);
        return registration != null
                && (registration.kind() == ObservationWriteKind.INSERTED || registration.kind() == ObservationWriteKind.EXISTING)
                && registration.status() == FieldExecutionStatus.MAPPED;
    }

    private void clearObservedRegistration() {
        observedRegistrations.clear();
    }

    private record ObservationRegistration(ObservationWriteKind kind, FieldExecutionStatus status) {
    }

    private enum ObservationWriteKind {
        INSERTED,
        EXISTING,
        CONFLICT
    }

    private boolean readyAutoCommit() {
        Boolean autoCommit = readAutoCommit();
        return autoCommit != null && autoCommit;
    }

    private Boolean readAutoCommit() {
        if (closed || closeAttempted) {
            return null;
        }
        try {
            return connection.getAutoCommit();
        } catch (SQLException exception) {
            abandonConnection();
            return null;
        }
    }

    private boolean begin() {
        try {
            connection.setAutoCommit(false);
            return true;
        } catch (SQLException exception) {
            abandonConnection();
            return false;
        }
    }

    private boolean connectionReusable() {
        return !closed && !closeAttempted && readAutoCommit() != null;
    }

    private DevOnlyJsonSubmitResult finishSubmit(DevOnlyJsonSubmitResult result) {
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new DevOnlyJsonSubmitResult.CommitUnknown(closeConnection("提交事务提交结果未知"), false);
        }
        return withReusable(result, restoreAutoCommitAfterSuccessfulRollback());
    }

    private DevOnlyJsonSubmitResult rollbackSubmit(String detail) {
        if (!rollbackOrAbandon()) {
            return new DevOnlyJsonSubmitResult.CommitUnknown(detail + "，回滚失败", false);
        }
        return withReusable(new DevOnlyJsonSubmitResult.DefiniteFailure(detail, true), restoreAutoCommitAfterSuccessfulRollback());
    }

    private DevOnlyJsonSubmitResult rollbackSubmitRejected(String reason) {
        if (!rollbackOrAbandon()) {
            return new DevOnlyJsonSubmitResult.CommitUnknown(reason + "，回滚失败", false);
        }
        return withReusable(new DevOnlyJsonSubmitResult.Rejected(reason, true), restoreAutoCommitAfterSuccessfulRollback());
    }

    private DevOnlyJsonSubmitResult withReusable(DevOnlyJsonSubmitResult result, boolean reusable) {
        if (result instanceof DevOnlyJsonSubmitResult.Accepted accepted) {
            return new DevOnlyJsonSubmitResult.Accepted(accepted.taskId(), reusable);
        }
        if (result instanceof DevOnlyJsonSubmitResult.Rejected rejected) {
            return new DevOnlyJsonSubmitResult.Rejected(rejected.reason(), reusable);
        }
        if (result instanceof DevOnlyJsonSubmitResult.DefiniteFailure failure) {
            return new DevOnlyJsonSubmitResult.DefiniteFailure(failure.reason(), reusable);
        }
        return result;
    }

    private DevOnlyJsonClaimResult finishClaim(DevOnlyJsonClaimResult result) {
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new DevOnlyJsonClaimResult.CommitUnknown(closeConnection("领取提交结果未知"), false);
        }
        boolean reusable = restoreAutoCommitAfterSuccessfulRollback();
        if (result instanceof DevOnlyJsonClaimResult.Claimed claimed) {
            return new DevOnlyJsonClaimResult.Claimed(claimed.taskId(), claimed.workerId(), reusable);
        }
        return new DevOnlyJsonClaimResult.None(reusable);
    }

    private DevOnlyJsonClaimResult rollbackClaim(String detail) {
        if (!rollbackOrAbandon()) {
            return new DevOnlyJsonClaimResult.CommitUnknown(detail + "，回滚失败", false);
        }
        return new DevOnlyJsonClaimResult.DefiniteFailure(detail, restoreAutoCommitAfterSuccessfulRollback());
    }

    private DevOnlyJsonLockResult rollbackLock(String detail) {
        if (!rollbackOrAbandon()) {
            return new DevOnlyJsonLockResult.CommitUnknown(detail + "，回滚失败", false);
        }
        boolean reusable = restoreAutoCommitAfterSuccessfulRollback();
        return new DevOnlyJsonLockResult.DefiniteFailure(detail, reusable);
    }

    private DevOnlyJsonCompleteResult finishCompleteExecution() {
        clearObservedRegistration();
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new DevOnlyJsonCompleteResult.CommitUnknown(closeConnection("完成提交结果未知"), false);
        }
        return new DevOnlyJsonCompleteResult.Completed(restoreAutoCommitAfterSuccessfulRollback());
    }

    private DevOnlyJsonCompleteResult rollbackCompleteExecution(String detail) {
        clearObservedRegistration();
        if (!rollbackOrAbandon()) {
            executeTransactionOpen = false;
            return new DevOnlyJsonCompleteResult.CommitUnknown(detail + "，回滚失败", false);
        }
        executeTransactionOpen = false;
        boolean reusable = restoreAutoCommitAfterSuccessfulRollback();
        return new DevOnlyJsonCompleteResult.DefiniteFailure(detail, reusable);
    }

    private DevOnlyJsonFailResult finishFail() {
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new DevOnlyJsonFailResult.CommitUnknown(closeConnection("失败记录提交结果未知"), false);
        }
        return new DevOnlyJsonFailResult.Recorded(restoreAutoCommitAfterSuccessfulRollback());
    }

    private DevOnlyJsonFailResult rollbackFail(String detail) {
        if (!rollbackOrAbandon()) {
            return new DevOnlyJsonFailResult.CommitUnknown(detail + "，回滚失败", false);
        }
        return new DevOnlyJsonFailResult.Unchanged(detail, restoreAutoCommitAfterSuccessfulRollback());
    }

    private boolean restoreAutoCommitAfterSuccessfulRollback() {
        if (closed || closeAttempted || connectionPhysicallyClosed) {
            return false;
        }
        try {
            connection.setAutoCommit(true);
            return true;
        } catch (SQLException exception) {
            releaseConnectionPhysically();
            return false;
        }
    }

    private boolean rollbackOrAbandon() {
        try {
            connection.rollback();
            return true;
        } catch (SQLException exception) {
            releaseConnectionPhysically();
            return false;
        }
    }

    private String closeConnection(String detail) {
        releaseConnectionPhysically();
        return detail;
    }

    private void abandonConnection() {
        closed = true;
        executeTransactionOpen = false;
        attemptCloseOnce();
    }

    private void releaseConnectionPhysically() {
        clearObservedRegistration();
        abandonConnection();
    }

    private void attemptCloseOnce() {
        if (closeAttempted) {
            return;
        }
        closeAttempted = true;
        try {
            connection.close();
            connectionPhysicallyClosed = true;
        } catch (SQLException exception) {
            connectionPhysicallyClosed = false;
        }
    }

    private static boolean duplicate(SQLException exception) {
        return exception.getErrorCode() == DevOnlyJsonTaskSql.DUPLICATE_KEY;
    }

    private enum SubmitWritePhase {
        NONE,
        TASK,
        CONTRACT,
        MAPPING
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    private record TaskRow(
            String taskId,
            boolean devOnly,
            RawPayloadRef rawPayloadRef,
            byte[] rawPayload,
            String fieldPath,
            Instant observedAt,
            ExecTaskStatus status,
            String workerId,
            Instant createdAt,
            Instant claimedAt,
            Instant finishedAt,
            String snapshotId,
            String snapshotRevision,
            String contractFamilyId,
            ExternalContractVersion externalVersion) {
    }
}