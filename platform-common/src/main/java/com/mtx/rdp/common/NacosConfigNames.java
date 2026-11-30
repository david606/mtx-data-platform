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

    /**
     * <pre>
     * 早期回退处理器成功关闭 Nacos 时写入的属性源名称。
     * 准入只认这个属性源，不认同名的普通配置值。
     */
    public static final String LOCAL_FALLBACK_SOURCE = "mtxRdpLocalFallback";

    /**
     * <pre>
     * 只存在于早期回退属性源内部的生效标记。
     * 命令行、环境变量和 YAML 里的同名值不能代替这个属性源。
     */
    public static final String LOCAL_FALLBACK_ENGAGED_KEY = "mtx.rdp.nacos.local-fallback-engaged";

    public static final String LOCAL_FALLBACK_ENGAGED = "engaged";

    private NacosConfigNames() {
    }

    public static String propertySourceName(String dataId) {
        return GROUP + "@" + dataId;
    }
}
