package com.mtx.rdp.worker;

import java.util.Map;

import com.mtx.rdp.common.NacosConfigNames;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * 显式本地回退开关
 * <pre>
 * 1. 跑在配置导入之前，只读取命令行、环境变量和系统属性中的 Profile。
 * 2. local 未打开回退时直接拒绝。回退变量为 true 且 Profile 恰好是 company 或 local 时，关闭 Nacos。
 * 3. 已给出其他 Profile 时直接失败，避免连接失败后再使用本地 YAML。
 * </pre>
 */
public class NacosLocalFallbackEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String REJECTED = "当前 Profile 不允许本地回退";

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String profileProperty = environment.getProperty("spring.profiles.active");
        RuntimeEnvironment.requireExplicitLocalFallback(profileProperty);
        if (!RuntimeEnvironment.localFallbackRequested()) {
            return;
        }
        if (RuntimeEnvironment.singleWorkstationProfile(profileProperty)) {
            environment.getPropertySources().addFirst(new MapPropertySource(
                    NacosConfigNames.LOCAL_FALLBACK_SOURCE,
                    Map.of(
                            "spring.cloud.nacos.config.enabled", "false",
                            NacosConfigNames.LOCAL_FALLBACK_ENGAGED_KEY, NacosConfigNames.LOCAL_FALLBACK_ENGAGED)));
            return;
        }
        if (profileProperty != null && !profileProperty.isBlank()) {
            throw new PlatformConfigurationException(REJECTED);
        }
    }
}
