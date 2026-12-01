package com.mtx.rdp.common;

import java.util.List;

/**
 * Profile 与 Nacos Namespace
 * <pre>
 * 1. development、company、local 对应 mtx-rdp-development，test 与 production 各自对应独立 Namespace。
 * 2. company 默认仍要连接 Nacos，只有显式回退变量为 true 才允许跳过。
 *    local 必须显式打开同一回退变量，否则直接拒绝，不连接 Nacos，也不改用 company。
 * 3. 回退开关不从 YAML 读取。
 * </pre>
 */
public final class RuntimeEnvironment {

    public static final String PROFILE_DEVELOPMENT = "development";

    public static final String PROFILE_TEST = "test";

    public static final String PROFILE_PRODUCTION = "production";

    public static final String PROFILE_COMPANY = "company";

    public static final String PROFILE_LOCAL = "local";

    public static final String NAMESPACE_DEVELOPMENT = "mtx-rdp-development";

    public static final String NAMESPACE_TEST = "mtx-rdp-test";

    public static final String NAMESPACE_PRODUCTION = "mtx-rdp-production";

    /**
     * 本地回退只认这个环境变量，或测试进程里的同名系统属性。不从 YAML 读取。
     */
    public static final String LOCAL_FALLBACK_VARIABLE = "MTX_RDP_CONFIG_LOCAL_FALLBACK";

    public static final String LOCAL_ISOLATION_REQUIRED =
            "local 必须显式设置 MTX_RDP_CONFIG_LOCAL_FALLBACK=true，拒绝连接 Nacos";

    private RuntimeEnvironment() {
    }

    /**
     * 环境变量优先于同名系统属性。
     * 只有值恰好是 true 才表示要求回退。
     */
    public static boolean localFallbackRequested() {
        String fromEnvironment = System.getenv(LOCAL_FALLBACK_VARIABLE);
        if (fromEnvironment != null) {
            return "true".equals(fromEnvironment);
        }
        return "true".equals(System.getProperty(LOCAL_FALLBACK_VARIABLE));
    }

    /**
     * local 未显式打开回退时拒绝启动。company 与其他 Profile 不在这里改变。
     */
    public static void requireExplicitLocalFallback(String profileProperty) {
        if (exactlyLocal(profileProperty) && !localFallbackRequested()) {
            throw new PlatformConfigurationException(LOCAL_ISOLATION_REQUIRED);
        }
    }

    /**
     * 属性值恰好只有 local。company、多个 Profile 和空白都不是。
     */
    public static boolean exactlyLocal(String profileProperty) {
        if (!singleWorkstationProfile(profileProperty)) {
            return false;
        }
        String[] parts = profileProperty.split(",");
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                return PROFILE_LOCAL.equals(trimmed);
            }
        }
        return false;
    }

    /**
     * 早期回退只接受单独的 company 或 local。
     * 空白、多个 Profile 和部署环境都不是回退条件。
     */
    public static boolean singleWorkstationProfile(String profileProperty) {
        if (profileProperty == null || profileProperty.isBlank()) {
            return false;
        }
        String[] parts = profileProperty.split(",");
        String profile = null;
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (profile != null) {
                return false;
            }
            profile = trimmed;
        }
        return PROFILE_COMPANY.equals(profile) || PROFILE_LOCAL.equals(profile);
    }

    /**
     * 本地回退许可
     * <pre>
     * 1. 仅当恰好一个 company 或 local，且没有 development、test、production 时允许。
     * 2. company 与 local 同时出现时不允许。
     * </pre>
     */
    public static boolean localFallbackPermitted(List<String> activeProfiles) {
        int workstationProfiles = 0;
        for (String profile : activeProfiles) {
            if (isDeployment(profile)) {
                return false;
            }
            if (isWorkstation(profile)) {
                workstationProfiles++;
            }
        }
        return workstationProfiles == 1;
    }

    /**
     * 当前 Profile 要求的 Namespace
     * <pre>
     * 1. test 对应 mtx-rdp-test，production 对应 mtx-rdp-production，其余三个已知环境对应 mtx-rdp-development。
     * 2. 部署环境与 company、local 混用，或多个部署环境同时出现时，直接失败。
     * </pre>
     */
    public static String requiredNamespace(List<String> activeProfiles) {
        String deployment = null;
        boolean workstation = false;
        for (String profile : activeProfiles) {
            if (isDeployment(profile)) {
                if (deployment != null) {
                    throw new PlatformConfigurationException("不能同时激活多个部署环境");
                }
                deployment = profile;
            } else if (isWorkstation(profile)) {
                if (workstation) {
                    throw new PlatformConfigurationException("不能同时激活 company 和 local");
                }
                workstation = true;
            }
        }
        if (deployment != null && workstation) {
            throw new PlatformConfigurationException("不能同时激活部署环境和开发环境");
        }
        if (deployment == null && !workstation) {
            throw new PlatformConfigurationException("未选择 development、test、production、company 或 local");
        }
        if (PROFILE_TEST.equals(deployment)) {
            return NAMESPACE_TEST;
        }
        if (PROFILE_PRODUCTION.equals(deployment)) {
            return NAMESPACE_PRODUCTION;
        }
        return NAMESPACE_DEVELOPMENT;
    }

    /**
     * 没有部署 Profile 时返回 null。company 与 local 仍走原来的开发环境校验。
     */
    public static String deploymentProfile(List<String> activeProfiles) {
        String deployment = null;
        boolean workstation = false;
        for (String profile : activeProfiles) {
            if (isDeployment(profile)) {
                if (deployment != null) {
                    throw new PlatformConfigurationException("不能同时激活多个部署环境");
                }
                deployment = profile;
            } else if (isWorkstation(profile)) {
                workstation = true;
            }
        }
        if (deployment != null && workstation) {
            throw new PlatformConfigurationException("不能同时激活部署环境和开发环境");
        }
        return deployment;
    }

    private static boolean isDeployment(String profile) {
        return PROFILE_DEVELOPMENT.equals(profile)
                || PROFILE_TEST.equals(profile)
                || PROFILE_PRODUCTION.equals(profile);
    }

    private static boolean isWorkstation(String profile) {
        return PROFILE_COMPANY.equals(profile) || PROFILE_LOCAL.equals(profile);
    }
}
