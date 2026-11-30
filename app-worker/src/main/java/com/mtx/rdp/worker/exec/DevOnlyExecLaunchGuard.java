package com.mtx.rdp.worker.exec;

/**
 * DEV_ONLY 执行入口的启动保护。
 * 本类不是 Spring Bean，不打开连接，也不在应用默认启动时领取任务。
 */
public final class DevOnlyExecLaunchGuard {

    public static final int LOCAL_PORT = 3306;

    public static final String DATABASE = "mtx_rdp_dev_only";

    private DevOnlyExecLaunchGuard() {
    }

    public static Decision decide(
            boolean explicitlyEnabled, String placement, String scope, String host, int port, String database) {
        if (!explicitlyEnabled) {
            return new Decision(false, "未显式启用 DEV_ONLY 执行");
        }
        if (!"LOCAL".equals(placement)) {
            return new Decision(false, "placement 不是 LOCAL");
        }
        if (!"DEV_ONLY".equals(scope)) {
            return new Decision(false, "scope 不是 DEV_ONLY");
        }
        if (!"127.0.0.1".equals(host) && !"localhost".equals(host) && !"::1".equals(host)) {
            return new Decision(false, "主机不是本机回环地址");
        }
        if (port != LOCAL_PORT) {
            return new Decision(false, "端口不是 3306");
        }
        if (!DATABASE.equals(database)) {
            return new Decision(false, "数据库不是 mtx_rdp_dev_only");
        }
        return new Decision(true, "允许显式执行");
    }

    public record Decision(boolean allowed, String reason) {

        public Decision {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("启动决定说明不能为空");
            }
        }
    }
}
