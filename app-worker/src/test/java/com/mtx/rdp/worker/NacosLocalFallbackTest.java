package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.common.NacosConfigNames;
import com.mtx.rdp.common.PlatformConfigurationException;
import com.mtx.rdp.common.RuntimeEnvironment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.PropertySource;

class NacosLocalFallbackTest {

    @BeforeEach
    @AfterEach
    void clearFallback() {
        System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
    }

    @Test
    void companyWithoutFallbackDoesNotStartFromLocalYaml() {
        PlatformConfigurationException failure = rootFailure(join("--spring.profiles.active=company", devArgs()));
        assertEquals("Nacos 服务地址未配置", failure.getMessage());
    }

    @Test
    void localWithoutFallbackDoesNotStartFromLocalYaml() {
        PlatformConfigurationException failure = rootFailure(join("--spring.profiles.active=local", devArgs()));
        assertEquals("Nacos 服务地址未配置", failure.getMessage());
    }

    @Test
    void companyExplicitFallbackStartsWithoutNacos() {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                .run(join("--spring.profiles.active=company", devArgs()))) {
            assertEquals("worker", context.getEnvironment().getProperty("mtx.rdp.role"));
            assertEquals("false", context.getEnvironment().getProperty("spring.cloud.nacos.config.enabled"));
            assertFalse(hasRemoteSource(context));
        }
    }

    @Test
    void localExplicitFallbackStartsWithoutNacos() {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                .run(join("--spring.profiles.active=local", devArgs()))) {
            assertEquals("LOCAL", context.getEnvironment().getProperty("mtx.rdp.dev.placement"));
            assertFalse(hasRemoteSource(context));
        }
    }

    @Test
    void deploymentProfilesRejectFallback() {
        System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
        for (String profile : new String[] {"development", "test", "production"}) {
            PlatformConfigurationException failure = rootFailure("--spring.profiles.active=" + profile);
            assertEquals("Nacos 服务地址未配置", failure.getMessage());
        }
    }

    private static boolean hasRemoteSource(ConfigurableApplicationContext context) {
        for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
            if (source.getName().startsWith(NacosConfigNames.GROUP + "@")) {
                return true;
            }
        }
        return false;
    }

    private static String[] devArgs() {
        return new String[] {
                "--mtx.rdp.dev.mysql.username=dev_only_user",
                "--mtx.rdp.dev.mysql.password=invalid-example",
                "--mtx.rdp.dev.doris.username=dev_only_user",
                "--mtx.rdp.dev.doris.password=invalid-example"
        };
    }

    private static String[] join(String profile, String[] args) {
        String[] result = new String[args.length + 1];
        result[0] = profile;
        System.arraycopy(args, 0, result, 1, args.length);
        return result;
    }

    private static PlatformConfigurationException rootFailure(String... args) {
        RuntimeException failure = assertThrows(RuntimeException.class, () -> {
            try (ConfigurableApplicationContext context = new SpringApplicationBuilder(WorkerApplication.class)
                    .run(args)) {
                context.stop();
            }
        });
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        assertInstanceOf(PlatformConfigurationException.class, root);
        return (PlatformConfigurationException) root;
    }
}
