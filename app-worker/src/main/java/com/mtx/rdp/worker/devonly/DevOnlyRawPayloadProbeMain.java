package com.mtx.rdp.worker.devonly;

/**
 * 手动运行本机 DEV_ONLY 原文探针。不由 Worker 默认启动调用。
 */
public final class DevOnlyRawPayloadProbeMain {

    private DevOnlyRawPayloadProbeMain() {
    }

    public static void main(String[] args) {
        DevOnlyRawPayloadProbeSettings settings;
        try {
            settings = DevOnlyRawPayloadProbeSettings.from(System.getenv());
        } catch (IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            System.exit(2);
            return;
        }
        DevOnlyRawPayloadProbe.Report report = new DevOnlyRawPayloadProbe().run(settings);
        System.out.print(report.toDisplayString());
        if (!report.cleaned()) {
            System.exit(1);
        }
    }
}
