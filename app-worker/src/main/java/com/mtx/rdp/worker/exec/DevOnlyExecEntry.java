package com.mtx.rdp.worker.exec;

/**
 * DEV_ONLY 的唯一执行入口。
 * 启动保护未通过时不调用 Worker。本类不是 Spring Bean，也不打开数据库连接。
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
        DevOnlyExecLaunchGuard.Decision decision = DevOnlyExecLaunchGuard.decide(
                explicitlyEnabled, placement, scope, host, port, database);
        if (!decision.allowed()) {
            return new DevOnlyExecRunResult(
                    DevOnlyExecRunResult.Kind.LAUNCH_REJECTED, decision.reason(), null, false);
        }
        if (worker == null) {
            throw new IllegalArgumentException("执行者不能为空");
        }
        return worker.runOnce(new Permit());
    }

    /**
     * 只有本入口能创建。Worker 收到它才允许领取。
     */
    static final class Permit {

        private Permit() {
        }
    }
}
