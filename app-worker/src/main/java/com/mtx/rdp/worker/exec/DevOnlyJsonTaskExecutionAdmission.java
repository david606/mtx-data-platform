package com.mtx.rdp.worker.exec;

import com.mtx.rdp.worker.exec.DevOnlyExecLaunchGuard.Decision;

/**
 * DEV_ONLY JSON 任务存储连接准入。在打开 JDBC 连接之前调用。
 */
public final class DevOnlyJsonTaskExecutionAdmission {

    private DevOnlyJsonTaskExecutionAdmission() {
    }

    public static Decision decide(
            boolean devOnlyRequest,
            boolean explicitlyEnabled,
            String placement,
            String scope,
            String host,
            int port,
            String database) {
        if (!devOnlyRequest) {
            return new Decision(false, "只允许 DEV_ONLY 请求");
        }
        return DevOnlyExecLaunchGuard.decide(explicitlyEnabled, placement, scope, host, port, database);
    }
}