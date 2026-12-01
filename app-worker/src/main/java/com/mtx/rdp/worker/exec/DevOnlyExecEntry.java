package com.mtx.rdp.worker.exec;

import com.mtx.rdp.writer.exec.DevOnlyRunningRead;
import java.sql.Connection;

/**
 * DEV_ONLY 的唯一执行入口。
 * 启动保护未通过时不调用 Worker。本类不是 Spring Bean，也不打开数据库连接。
 * 准入读取的是 Worker 所持 DevOnlyExecTaskStore 的同一条连接。
 */
public final class DevOnlyExecEntry {

    private DevOnlyExecEntry() {
    }

    public static DevOnlyExecRunResult runOnce(
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database,
            DevOnlyExecWorker worker) {
        return admit(explicitlyEnabled, placement, scope, host, port, database, worker,
                worker == null ? null : worker.executionConnection(), false, null);
    }

    /**
     * 只处理这个请求键。空键在启动保护之后拒绝，不会退回扫描其他 PENDING 任务。
     */
    public static DevOnlyExecRunResult runOnce(
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database,
            DevOnlyExecWorker worker,
            String requestKey) {
        return admit(explicitlyEnabled, placement, scope, host, port, database, worker,
                worker == null ? null : worker.executionConnection(), true, requestKey);
    }

    /**
     * 在第一次领取之前只读扫描遗留 RUNNING。启动保护未通过时不查询。
     */
    public static DevOnlyRunningRead readRunning(
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database,
            DevOnlyExecWorker worker) {
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyExecLaunchGuard.decide(
                explicitlyEnabled, placement, scope, host, port, database);
        if (!decision.allowed()) {
            return new DevOnlyRunningRead.Unavailable(decision.reason(), true);
        }
        if (worker == null) {
            throw new IllegalArgumentException("执行者不能为空");
        }
        Connection connection = worker.executionConnection();
        if (connection == null) {
            return new DevOnlyRunningRead.Unavailable("无法读取执行连接", true);
        }
        DevOnlyExecLaunchGuard.Decision target = DevOnlyJdbcTarget.inspect(connection);
        if (!target.allowed()) {
            return new DevOnlyRunningRead.Unavailable(target.reason(), true);
        }
        return worker.readRunning(new Permit(connection));
    }

    static DevOnlyExecRunResult admit(
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database,
            DevOnlyExecWorker worker,
            Connection connection) {
        return admit(explicitlyEnabled, placement, scope, host, port, database, worker, connection, false, null);
    }

    private static DevOnlyExecRunResult admit(
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database,
            DevOnlyExecWorker worker,
            Connection connection,
            boolean onlyRequestKey,
            String requestKey) {
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyExecLaunchGuard.decide(
                explicitlyEnabled, placement, scope, host, port, database);
        if (!decision.allowed()) {
            return rejected(decision.reason());
        }
        if (onlyRequestKey && (requestKey == null || requestKey.isEmpty())) {
            return rejected("验收请求键不能为空");
        }
        if (worker == null) {
            throw new IllegalArgumentException("执行者不能为空");
        }
        if (connection == null || connection != worker.executionConnection()) {
            return rejected(connection == null ? "无法读取执行连接" : "校验连接与执行连接不一致");
        }
        DevOnlyExecLaunchGuard.Decision target = DevOnlyJdbcTarget.inspect(connection);
        if (!target.allowed()) {
            return rejected(target.reason());
        }
        Permit permit = new Permit(connection);
        if (onlyRequestKey) {
            return worker.runAccepted(permit, requestKey);
        }
        return worker.runOnce(permit);
    }

    private static DevOnlyExecRunResult rejected(String reason) {
        return new DevOnlyExecRunResult(
                DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, reason, null, false, false);
    }

    /**
     * 只有本入口能创建。许可绑定已校验的那条执行连接。
     */
    static final class Permit {

        private final Connection connection;

        private Permit(Connection connection) {
            this.connection = connection;
        }

        Connection connection() {
            return connection;
        }
    }
}
