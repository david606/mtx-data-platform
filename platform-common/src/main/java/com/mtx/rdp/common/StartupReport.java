package com.mtx.rdp.common;

import java.util.List;

/**
 * 一次启动校验的结果。开发环境标签是 LOCAL 或 COMPANY。部署环境标签是 DEVELOPMENT、TEST 或 PRODUCTION。
 */
public record StartupReport(
        String applicationName,
        ApplicationRole role,
        List<String> activeProfiles,
        String environmentLabel) {
}
