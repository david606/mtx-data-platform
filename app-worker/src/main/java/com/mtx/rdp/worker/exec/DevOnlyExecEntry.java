package com.mtx.rdp.worker.exec;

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
                worker == null ? null : worker.executionConnection());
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
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyExecLaunchGuard.decide(
                explicitlyEnabled, placement, scope, host, port, database);
        if (!decision.allowed()) {
            return rejected(decision.reason());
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
        return worker.runOnce(new Permit(connection));
    }

    private static DevOnlyExecRunResult rejected(String reason) {
        return new DevOnlyExecRunResult(DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, reason, null, false);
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
