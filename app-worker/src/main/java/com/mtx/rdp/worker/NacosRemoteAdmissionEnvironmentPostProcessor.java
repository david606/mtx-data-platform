package com.mtx.rdp.worker;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.mtx.rdp.common.NacosConfigNames;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;

/**
 * 远程属性源准入
 * <pre>
 * 1. 在配置数据加载之后、Bean 创建之前执行。
 * 2. 只检查名为 MTX_RDP@DataId 的属性源及其来源标记，不用 Environment.getProperty 判断来源。
 * 3. 只有早期处理器写入的专用属性源带有生效标记时，才跳过远程检查。
 * </pre>
 */
public class NacosRemoteAdmissionEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final Map<String, String> REQUIRED_SOURCES = requiredSources();

    private static Map<String, String> requiredSources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put(NacosConfigNames.COMMON_DATA_ID, NacosConfigNames.SOURCE_COMMON);
        sources.put(NacosConfigNames.WORKER_DATA_ID, NacosConfigNames.SOURCE_WORKER);
        return Map.copyOf(sources);
    }

    /**
     * 排在配置加载之后，才能看见远程属性源。
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    /**
     * 核对远程配置是否可以进入 Bean 创建
     * <pre>
     * 1. 未知 Profile 不在这里拒绝，留给原有开发环境校验。
     * 2. 跳过远程检查前，必须在专用属性源上读到生效标记。
     * 3. 刷新必须关闭，Namespace 必须与 Profile 一致，两份远程源必须带上各自来源标记。
     * </pre>
     */
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<String> profiles = List.of(environment.getActiveProfiles());
        if (profiles.stream().noneMatch(NacosRemoteAdmissionEnvironmentPostProcessor::isKnownProfile)) {
            return;
        }
        if (explicitFallback(environment)) {
            return;
        }
        if (!Boolean.FALSE.equals(environment.getProperty(
                "spring.cloud.nacos.config.refresh-enabled", Boolean.class))) {
            throw new PlatformConfigurationException("Nacos 动态刷新必须关闭");
        }
        String namespace = environment.getProperty("spring.cloud.nacos.config.namespace", "");
        String expectedNamespace = RuntimeEnvironment.requiredNamespace(profiles);
        if (!expectedNamespace.equals(namespace)) {
            throw new PlatformConfigurationException(
                    "Profile " + String.join(",", profiles) + " 与 Namespace " + namespace + " 不一致");
        }
        for (Map.Entry<String, String> required : REQUIRED_SOURCES.entrySet()) {
            EnumerablePropertySource<?> source = findSource(environment, required.getKey());
            if (source == null || source.getPropertyNames().length == 0) {
                throw new PlatformConfigurationException(
                        "未加载远程配置 " + NacosConfigNames.propertySourceName(required.getKey()));
            }
            Object marker = source.getProperty(NacosConfigNames.SOURCE_KEY);
            if (!required.getValue().equals(marker == null ? null : String.valueOf(marker))) {
                throw new PlatformConfigurationException(
                        "远程配置 " + NacosConfigNames.propertySourceName(required.getKey())
                                + " 缺少来源标记 " + required.getValue());
            }
        }
    }

    /**
     * 只承认早期回退属性源里的生效标记。
     * 同名的命令行、环境变量或 YAML 值不能跳过远程检查。
     */
    private static boolean explicitFallback(ConfigurableEnvironment environment) {
        PropertySource<?> source = environment.getPropertySources().get(NacosConfigNames.LOCAL_FALLBACK_SOURCE);
        if (!(source instanceof EnumerablePropertySource<?> engaged)
                || !NacosConfigNames.LOCAL_FALLBACK_SOURCE.equals(source.getName())) {
            return false;
        }
        return "false".equals(String.valueOf(engaged.getProperty("spring.cloud.nacos.config.enabled")))
                && NacosConfigNames.LOCAL_FALLBACK_ENGAGED.equals(
                        String.valueOf(engaged.getProperty(NacosConfigNames.LOCAL_FALLBACK_ENGAGED_KEY)));
    }

    /**
     * 按 MTX_RDP@DataId 查找属性源，名称后的空格匹配加载器追加的后缀。
     */
    private static EnumerablePropertySource<?> findSource(ConfigurableEnvironment environment, String dataId) {
        String expectedName = NacosConfigNames.propertySourceName(dataId);
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable
                    && (expectedName.equals(source.getName()) || source.getName().startsWith(expectedName + " "))) {
                return enumerable;
            }
        }
        return null;
    }

    private static boolean isKnownProfile(String profile) {
        return RuntimeEnvironment.PROFILE_DEVELOPMENT.equals(profile)
                || RuntimeEnvironment.PROFILE_TEST.equals(profile)
                || RuntimeEnvironment.PROFILE_PRODUCTION.equals(profile)
                || RuntimeEnvironment.PROFILE_COMPANY.equals(profile)
                || RuntimeEnvironment.PROFILE_LOCAL.equals(profile);
    }
}
