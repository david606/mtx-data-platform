package com.mtx.rdp.common;

/**
 * Nacos 配置名称。
 * 只保存 ADR-0006 已接受的 Group、Data ID 和来源标记，不连接配置中心。
 */
public final class NacosConfigNames {

    public static final String GROUP = "MTX_RDP";

    public static final String COMMON_DATA_ID = "mtx-rdp-common.yaml";

    public static final String ADMIN_DATA_ID = "mtx-rdp-admin.yaml";

    public static final String WORKER_DATA_ID = "mtx-rdp-worker.yaml";

    public static final String SOURCE_KEY = "mtx.rdp.config.source";

    public static final String SOURCE_COMMON = "common";

    public static final String SOURCE_ADMIN = "admin";

    public static final String SOURCE_WORKER = "worker";

    private NacosConfigNames() {
    }

    public static String propertySourceName(String dataId) {
        return GROUP + "@" + dataId;
    }
}
