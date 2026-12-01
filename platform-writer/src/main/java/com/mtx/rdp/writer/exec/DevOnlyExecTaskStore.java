package com.mtx.rdp.writer.exec;

import com.mtx.rdp.core.exec.ExecClaimResult;
import com.mtx.rdp.core.exec.ExecCompleteResult;
import com.mtx.rdp.core.exec.ExecCompletion;
import com.mtx.rdp.core.exec.ExecCreateResult;
import com.mtx.rdp.core.exec.ExecTaskDraft;
import com.mtx.rdp.core.exec.ExecTaskIdentity;
import com.mtx.rdp.core.exec.ExecTaskIdempotency;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * DEV_ONLY 任务和尝试的 JDBC 访问。
 * <pre>
 * 1. 只访问 mtx_rdp_dev_only 的两张执行表，语句自带库名。
 * 2. 不执行 USE，也不使用 ON DUPLICATE KEY UPDATE。
 * 3. 连接由调用方传入。本类不打开连接，也不创建连接池。
 * 4. 工程当前没有 MyBatis-Plus 会话、DataSource 或事务管理器。创建、查询、领取和完成都用同一条连接上的显式 SQL。
 * 5. 只在连接处于自动提交时开启自己的事务。连接已有未提交事务时不执行语句，不回滚，也不另开连接。
 * 6. 提交抛错后关闭连接，不再查询或写入。
 * </pre>
 */
public final class DevOnlyExecTaskStore {

    private final Connection connection;

    private boolean closed;

    public DevOnlyExecTaskStore(Connection connection) {
        if (connection == null) {
            throw new IllegalArgumentException("连接不能为空");
        }
        this.connection = connection;
    }

    /**
     * 返回构造时传入的同一条连接，供启动准入读取目标。不打开第二条连接。
     */
    public Connection executionConnection() {
        return connection;
    }

    public ExecCreateResult create(ExecTaskDraft draft, Instant createdAt) {
        if (draft == null || createdAt == null) {
            throw new IllegalArgumentException("创建参数不能为空");
        }
        if (closed) {
            return new ExecCreateResult.DefiniteFailure("连接已关闭", false);
        }
        Boolean autoCommit = readAutoCommit();
        if (autoCommit == null) {
            return new ExecCreateResult.DefiniteFailure("无法读取连接事务状态，连接不可继续复用", false);
        }
        if (!autoCommit) {
            return new ExecCreateResult.DefiniteFailure("连接已有未提交事务，本次创建不接管", true);
        }
        if (!begin()) {
            return new ExecCreateResult.DefiniteFailure("未能开始本次创建事务，连接不可继续复用", false);
        }
        try {
            StoredTask stored = selectByRequestKey(draft.requestKey());
            if (stored != null) {
                return finishCreate(compare(draft, stored));
            }
            RawPayloadRef taskId = RawPayloadRef.generate();
            insertTask(taskId, draft, createdAt);
            return finishCreate(new ExecCreateResult.Created(identity(taskId, draft), true));
        } catch (SQLException exception) {
            if (!duplicate(exception)) {
                return rollbackCreate("创建任务失败");
            }
            try {
                StoredTask stored = selectByRequestKey(draft.requestKey());
                if (stored == null) {
                    return rollbackCreate("唯一键冲突后没有读到已提交任务");
                }
                return finishCreate(compare(draft, stored));
            } catch (SQLException readFailure) {
                return rollbackCreate("唯一键冲突后读取已提交任务失败");
            } catch (IllegalArgumentException invalid) {
                return rollbackCreate("已提交任务的标识无效");
            }
        } catch (IllegalArgumentException invalid) {
            return rollbackCreate("已提交任务的标识无效");
        }
    }

    public ExecClaimResult claim(String workerId, Instant startedAt) {
        return claimSelected(workerId, startedAt, null);
    }

    /**
     * 只锁定这个请求键的 PENDING 行。没有匹配行时不领取其他任务。
     */
    public ExecClaimResult claim(String workerId, Instant startedAt, String requestKey) {
        if (requestKey == null || requestKey.isEmpty()) {
            throw new IllegalArgumentException("请求键不能为空");
        }
        return claimSelected(workerId, startedAt, requestKey);
    }

    /**
     * 只读当前全部 RUNNING 任务和对应的未完成尝试。不开启事务，不锁定，也不更新行。
     */
    public DevOnlyRunningRead readRunning() {
        if (closed) {
            return new DevOnlyRunningRead.Unavailable("连接已关闭", false);
        }
        Boolean autoCommit = readAutoCommit();
        if (autoCommit == null) {
            return new DevOnlyRunningRead.Unavailable("无法读取连接事务状态，连接不可继续复用", false);
        }
        if (!autoCommit) {
            return new DevOnlyRunningRead.Unavailable("连接已有未提交事务，本次扫描不接管", true);
        }
        try {
            return selectRunning();
        } catch (SQLException exception) {
            return new DevOnlyRunningRead.Unavailable("启动扫描失败", false);
        } catch (IllegalArgumentException exception) {
            return new DevOnlyRunningRead.Unavailable("启动扫描读到的标识无效", false);
        }
    }

    /**
     * 只读当前请求键的任务和尝试。不开启事务，也不更新行。
     */
    public DevOnlyExecRead readSnapshot(String requestKey) {
        if (requestKey == null || requestKey.isEmpty()) {
            throw new IllegalArgumentException("请求键不能为空");
        }
        if (closed) {
            return new DevOnlyExecRead.Unavailable("连接已关闭", false);
        }
        Boolean autoCommit = readAutoCommit();
        if (autoCommit == null) {
            return new DevOnlyExecRead.Unavailable("无法读取连接事务状态，连接不可继续复用", false);
        }
        if (!autoCommit) {
            return new DevOnlyExecRead.Unavailable("连接已有未提交事务，本次查询不接管", true);
        }
        try {
            TaskState state = selectTaskState(requestKey);
            if (state == null) {
                return new DevOnlyExecRead.Missing(true);
            }
            AttemptState attempt = selectAttempt(state.taskId());
            return new DevOnlyExecRead.Ready(new DevOnlyExecSnapshot(
                    state.taskId(),
                    state.status(),
                    state.workerId(),
                    state.failureCategory(),
                    state.failureDetail(),
                    attempt == null ? null : attempt.outcome(),
                    attempt == null ? null : attempt.failureCategory(),
                    attempt == null ? null : attempt.pipelineOutcome(),
                    attempt == null ? null : attempt.payloadLength(),
                    attempt == null ? null : attempt.payloadSha256(),
                    attempt != null), true);
        } catch (SQLException | IllegalArgumentException exception) {
            return new DevOnlyExecRead.Unavailable("读取任务状态失败", true);
        }
    }

    private ExecClaimResult claimSelected(String workerId, Instant startedAt, String requestKey) {
        if (workerId == null || workerId.isEmpty() || startedAt == null) {
            throw new IllegalArgumentException("领取参数不能为空");
        }
        if (closed) {
            return new ExecClaimResult.DefiniteFailure("连接已关闭", false);
        }
        Boolean autoCommit = readAutoCommit();
        if (autoCommit == null) {
            return new ExecClaimResult.DefiniteFailure("无法读取连接事务状态，连接不可继续复用", false);
        }
        if (!autoCommit) {
            return new ExecClaimResult.DefiniteFailure("连接已有未提交事务，本次领取不接管", true);
        }
        if (!begin()) {
            return new ExecClaimResult.DefiniteFailure("未能开始本次领取事务，连接不可继续复用", false);
        }
        try {
            byte[] locked = requestKey == null ? lockPending() : lockPending(requestKey);
            if (locked == null) {
                return finishClaim(new ExecClaimResult.None(true));
            }
            RawPayloadRef taskId = RawPayloadRef.fromBytes(locked);
            byte[] reference = selectPayloadRef(locked);
            if (reference == null) {
                return rollbackClaim("锁定的任务没有原文引用");
            }
            if (update(DevOnlyExecSql.MARK_RUNNING, statement -> {
                statement.setString(1, workerId);
                statement.setTimestamp(2, Timestamp.from(startedAt));
                statement.setBytes(3, locked);
            }) != 1) {
                return rollbackClaim("领取更新影响行数不是 1");
            }
            RawPayloadRef attemptId = RawPayloadRef.generate();
            if (update(DevOnlyExecSql.INSERT_ATTEMPT, statement -> {
                statement.setBytes(1, attemptId.toBytes());
                statement.setBytes(2, locked);
                statement.setString(3, workerId);
                statement.setTimestamp(4, Timestamp.from(startedAt));
            }) != 1) {
                return rollbackClaim("尝试插入影响行数不是 1");
            }
            return finishClaim(new ExecClaimResult.Claimed(
                    taskId, attemptId, RawPayloadRef.fromBytes(reference), workerId, true));
        } catch (SQLException exception) {
            return rollbackClaim("领取失败");
        } catch (IllegalArgumentException exception) {
            return rollbackClaim("锁定的任务标识无效");
        }
    }

    public ExecCompleteResult complete(ExecCompletion completion) {
        if (completion == null) {
            throw new IllegalArgumentException("完成参数不能为空");
        }
        if (closed) {
            return new ExecCompleteResult.DefiniteFailure("连接已关闭", false);
        }
        Boolean autoCommit = readAutoCommit();
        if (autoCommit == null) {
            return new ExecCompleteResult.DefiniteFailure("无法读取连接事务状态，连接不可继续复用", false);
        }
        if (!autoCommit) {
            return new ExecCompleteResult.DefiniteFailure("连接已有未提交事务，本次完成不接管", true);
        }
        if (!begin()) {
            return new ExecCompleteResult.DefiniteFailure("未能开始本次完成事务，连接不可继续复用", false);
        }
        try {
            int taskRows = update(DevOnlyExecSql.COMPLETE_TASK, statement -> bindTask(statement, completion));
            if (taskRows != 1) {
                return rollbackComplete("任务完成更新影响行数不是 1");
            }
            int attemptRows = update(DevOnlyExecSql.COMPLETE_ATTEMPT, statement -> bindAttempt(statement, completion));
            if (attemptRows != 1) {
                return rollbackComplete("尝试完成更新影响行数不是 1");
            }
            return finishComplete();
        } catch (SQLException exception) {
            return rollbackComplete("完成更新失败");
        }
    }

    /**
     * 关闭连接。提交结果未知后调用，重复调用不再访问数据库。
     */
    public void discardConnection() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            connection.close();
        } catch (SQLException exception) {
            closed = true;
        }
    }

    private ExecCreateResult compare(ExecTaskDraft draft, StoredTask stored) {
        ExecTaskIdentity identity = new ExecTaskIdentity(
                stored.taskId(), draft.requestKey(), stored.taskType(), stored.rawPayloadRef());
        if (ExecTaskIdempotency.sameCreation(
                stored.taskType(), stored.rawPayloadRef(), draft.taskType(), draft.rawPayloadRef())) {
            return new ExecCreateResult.Existing(identity, true);
        }
        return new ExecCreateResult.Conflict(draft.requestKey(), true);
    }

    private ExecTaskIdentity identity(RawPayloadRef taskId, ExecTaskDraft draft) {
        return new ExecTaskIdentity(taskId, draft.requestKey(), draft.taskType(), draft.rawPayloadRef());
    }

    private StoredTask selectByRequestKey(String requestKey) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.SELECT_BY_REQUEST_KEY)) {
            statement.setString(1, requestKey);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                StoredTask stored = new StoredTask(
                        RawPayloadRef.fromBytes(rows.getBytes(1)),
                        rows.getString(2),
                        RawPayloadRef.fromBytes(rows.getBytes(3)));
                if (rows.next()) {
                    throw new SQLException("同一请求键读到多行");
                }
                return stored;
            }
        }
    }

    private void insertTask(RawPayloadRef taskId, ExecTaskDraft draft, Instant createdAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.INSERT_TASK)) {
            statement.setBytes(1, taskId.toBytes());
            statement.setString(2, draft.requestKey());
            statement.setString(3, draft.taskType());
            statement.setBytes(4, draft.rawPayloadRef().toBytes());
            statement.setTimestamp(5, Timestamp.from(createdAt));
            if (statement.executeUpdate() != 1) {
                throw new SQLException("创建没有写入恰好一行");
            }
        }
    }

    private byte[] lockPending() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.LOCK_PENDING);
             ResultSet rows = statement.executeQuery()) {
            return one(rows, "领取锁定了多行");
        }
    }

    private byte[] lockPending(String requestKey) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.LOCK_PENDING_BY_REQUEST_KEY)) {
            statement.setString(1, requestKey);
            try (ResultSet rows = statement.executeQuery()) {
                return one(rows, "领取锁定了多行");
            }
        }
    }

    private TaskState selectTaskState(String requestKey) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.SELECT_TASK_STATE)) {
            statement.setString(1, requestKey);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                TaskState state = new TaskState(
                        RawPayloadRef.fromBytes(rows.getBytes(1)),
                        rows.getString(2),
                        rows.getString(3),
                        rows.getString(4),
                        rows.getString(5));
                if (rows.next()) {
                    throw new SQLException("同一请求键读到多行");
                }
                return state;
            }
        }
    }

    private AttemptState selectAttempt(RawPayloadRef taskId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.SELECT_ATTEMPT_STATE)) {
            statement.setBytes(1, taskId.toBytes());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                int lengthValue = rows.getInt(4);
                Integer length = rows.wasNull() ? null : lengthValue;
                AttemptState state = new AttemptState(
                        rows.getString(1),
                        rows.getString(2),
                        rows.getString(3),
                        length,
                        rows.getBytes(5));
                if (rows.next()) {
                    throw new SQLException("同一任务读到多次尝试");
                }
                return state;
            }
        }
    }

    private DevOnlyRunningRead selectRunning() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.SELECT_RUNNING);
                ResultSet rows = statement.executeQuery()) {
            List<DevOnlyRunningRead.Task> tasks = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            while (rows.next()) {
                DevOnlyRunningRead read = appendRunning(tasks, seen, rows);
                if (read != null) {
                    return read;
                }
            }
            return new DevOnlyRunningRead.Found(tasks, true);
        }
    }

    private static DevOnlyRunningRead appendRunning(
            List<DevOnlyRunningRead.Task> tasks, Set<String> seen, ResultSet rows) throws SQLException {
        RawPayloadRef taskId = RawPayloadRef.fromBytes(rows.getBytes(1));
        if (!seen.add(taskId.text())) {
            return new DevOnlyRunningRead.Unavailable("同一任务读到多次未完成尝试", true);
        }
        String workerId = rows.getString(2);
        Timestamp startedAt = rows.getTimestamp(3);
        byte[] attemptBytes = rows.getBytes(4);
        String attemptWorkerId = rows.getString(5);
        Timestamp attemptStartedAt = rows.getTimestamp(6);
        if (workerId == null || workerId.isBlank() || startedAt == null) {
            return new DevOnlyRunningRead.Unavailable("RUNNING 行缺少执行者或开始时间", true);
        }
        if (attemptBytes == null) {
            if (attemptWorkerId != null || attemptStartedAt != null) {
                return new DevOnlyRunningRead.Unavailable("未完成尝试标识不完整", true);
            }
            tasks.add(new DevOnlyRunningRead.Task(taskId, workerId, startedAt.toInstant(), null, null, null));
            return null;
        }
        if (attemptWorkerId == null || attemptWorkerId.isBlank() || attemptStartedAt == null) {
            return new DevOnlyRunningRead.Unavailable("未完成尝试标识不完整", true);
        }
        tasks.add(new DevOnlyRunningRead.Task(
                taskId,
                workerId,
                startedAt.toInstant(),
                RawPayloadRef.fromBytes(attemptBytes),
                attemptWorkerId,
                attemptStartedAt.toInstant()));
        return null;
    }

    private static byte[] one(ResultSet rows, String many) throws SQLException {
        if (!rows.next()) {
            return null;
        }
        byte[] value = rows.getBytes(1);
        if (rows.next()) {
            throw new SQLException(many);
        }
        return value;
    }

    private byte[] selectPayloadRef(byte[] taskId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyExecSql.SELECT_PAYLOAD_REF)) {
            statement.setBytes(1, taskId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                byte[] reference = rows.getBytes(1);
                if (rows.next()) {
                    throw new SQLException("同一任务读到多个原文引用");
                }
                return reference;
            }
        }
    }

    private void bindTask(PreparedStatement statement, ExecCompletion completion) throws SQLException {
        statement.setString(1, completion.status().name());
        statement.setTimestamp(2, Timestamp.from(completion.finishedAt()));
        if (completion.failureCategory() == null) {
            statement.setNull(3, Types.VARCHAR);
            statement.setNull(4, Types.VARCHAR);
        } else {
            statement.setString(3, completion.failureCategory());
            statement.setString(4, completion.failureDetail());
        }
        statement.setBytes(5, completion.taskId().toBytes());
        statement.setString(6, completion.workerId());
    }

    private void bindAttempt(PreparedStatement statement, ExecCompletion completion) throws SQLException {
        statement.setTimestamp(1, Timestamp.from(completion.finishedAt()));
        statement.setString(2, completion.status().name());
        if (completion.failureCategory() == null) {
            statement.setNull(3, Types.VARCHAR);
            statement.setNull(4, Types.VARCHAR);
        } else {
            statement.setString(3, completion.failureCategory());
            statement.setString(4, completion.failureDetail());
        }
        if (completion.pipelineOutcome() == null) {
            statement.setNull(5, Types.VARCHAR);
        } else {
            statement.setString(5, completion.pipelineOutcome());
        }
        if (completion.payloadLength() == null) {
            statement.setNull(6, Types.INTEGER);
        } else {
            statement.setInt(6, completion.payloadLength());
        }
        byte[] sha256 = completion.payloadSha256();
        if (sha256 == null) {
            statement.setNull(7, Types.BINARY);
        } else {
            statement.setBytes(7, sha256);
        }
        statement.setBytes(8, completion.taskId().toBytes());
        statement.setString(9, completion.workerId());
    }

    private int update(String sql, Binder binder) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            return statement.executeUpdate();
        }
    }

    private Boolean readAutoCommit() {
        try {
            return connection.getAutoCommit();
        } catch (SQLException exception) {
            closed = true;
            return null;
        }
    }

    private boolean begin() {
        try {
            connection.setAutoCommit(false);
            return true;
        } catch (SQLException exception) {
            closed = true;
            return false;
        }
    }

    private ExecCreateResult finishCreate(ExecCreateResult result) {
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new ExecCreateResult.CommitUnknown(closeConnection("创建提交结果未知"), false);
        }
        return withReusable(result, restoreAutoCommit());
    }

    private ExecCreateResult withReusable(ExecCreateResult result, boolean reusable) {
        if (result instanceof ExecCreateResult.Created created) {
            return new ExecCreateResult.Created(created.task(), reusable);
        }
        if (result instanceof ExecCreateResult.Existing existing) {
            return new ExecCreateResult.Existing(existing.task(), reusable);
        }
        if (result instanceof ExecCreateResult.Conflict conflict) {
            return new ExecCreateResult.Conflict(conflict.requestKey(), reusable);
        }
        return result;
    }

    private ExecClaimResult finishClaim(ExecClaimResult result) {
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new ExecClaimResult.CommitUnknown(closeConnection("领取提交结果未知"), false);
        }
        boolean reusable = restoreAutoCommit();
        if (result instanceof ExecClaimResult.Claimed claimed) {
            return new ExecClaimResult.Claimed(
                    claimed.taskId(), claimed.attemptId(), claimed.rawPayloadRef(), claimed.workerId(), reusable);
        }
        return new ExecClaimResult.None(reusable);
    }

    private ExecCompleteResult finishComplete() {
        try {
            connection.commit();
        } catch (SQLException exception) {
            return new ExecCompleteResult.CommitUnknown(closeConnection("完成提交结果未知"), false);
        }
        return new ExecCompleteResult.Completed(restoreAutoCommit());
    }

    private ExecCreateResult rollbackCreate(String detail) {
        try {
            connection.rollback();
        } catch (SQLException exception) {
            return new ExecCreateResult.CommitUnknown(closeConnection(detail + "，回滚失败，提交结果未知"), false);
        }
        return new ExecCreateResult.DefiniteFailure(detail, restoreAutoCommit());
    }

    private ExecClaimResult rollbackClaim(String detail) {
        try {
            connection.rollback();
        } catch (SQLException exception) {
            return new ExecClaimResult.CommitUnknown(closeConnection(detail + "，回滚失败，提交结果未知"), false);
        }
        return new ExecClaimResult.DefiniteFailure(detail, restoreAutoCommit());
    }

    private ExecCompleteResult rollbackComplete(String detail) {
        try {
            connection.rollback();
        } catch (SQLException exception) {
            return new ExecCompleteResult.CommitUnknown(closeConnection(detail + "，回滚失败，提交结果未知"), false);
        }
        return new ExecCompleteResult.DefiniteFailure(detail, restoreAutoCommit());
    }

    private boolean restoreAutoCommit() {
        try {
            connection.setAutoCommit(true);
            return true;
        } catch (SQLException exception) {
            closed = true;
            return false;
        }
    }

    private String closeConnection(String detail) {
        closed = true;
        try {
            connection.close();
            return detail;
        } catch (SQLException exception) {
            return detail + "，关闭连接失败";
        }
    }

    private static boolean duplicate(SQLException exception) {
        return exception.getErrorCode() == DevOnlyExecSql.DUPLICATE_KEY;
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    private record StoredTask(RawPayloadRef taskId, String taskType, RawPayloadRef rawPayloadRef) {
    }

    private record TaskState(
            RawPayloadRef taskId,
            String status,
            String workerId,
            String failureCategory,
            String failureDetail) {
    }

    private record AttemptState(
            String outcome,
            String failureCategory,
            String pipelineOutcome,
            Integer payloadLength,
            byte[] payloadSha256) {
    }
}
