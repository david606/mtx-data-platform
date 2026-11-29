package com.mtx.rdp.worker;

import com.mtx.rdp.common.NacosConfigNames;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;

/**
 * 由父测试拉起的独立进程。
 * 父进程通过真实环境变量传入回退开关，本进程只打印早期回退是否生效。
 */
final class LocalFallbackProcess {

    static final String ENGAGED = "RESULT FALLBACK_ENGAGED";

    private LocalFallbackProcess() {
    }

    public static void main(String[] args) {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class).run(args)) {
            if (engaged(context)) {
                System.out.println(ENGAGED);
            } else {
                System.out.println("RESULT FALLBACK_ABSENT");
            }
        }
    }

    private static boolean engaged(ConfigurableApplicationContext context) {
        PropertySource<?> source = context.getEnvironment().getPropertySources()
                .get(NacosConfigNames.LOCAL_FALLBACK_SOURCE);
        if (!(source instanceof EnumerablePropertySource<?> engaged)) {
            return false;
        }
        boolean disabled = "false".equals(String.valueOf(
                engaged.getProperty("spring.cloud.nacos.config.enabled")));
        boolean marked = NacosConfigNames.LOCAL_FALLBACK_ENGAGED.equals(String.valueOf(
                engaged.getProperty(NacosConfigNames.LOCAL_FALLBACK_ENGAGED_KEY)));
        return disabled && marked && !hasRemoteSource(context);
    }

    private static boolean hasRemoteSource(ConfigurableApplicationContext context) {
        for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
            if (source.getName().startsWith(NacosConfigNames.GROUP + "@")) {
                return true;
            }
        }
        return false;
    }
}
